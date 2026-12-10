/*
 * Licensed to the Apache Software Foundation (ASF) under one or more
 * contributor license agreements.  See the NOTICE file distributed with
 * this work for additional information regarding copyright ownership.
 * The ASF licenses this file to You under the Apache License, Version 2.0
 * (the "License"); you may not use this file except in compliance with
 * the License.  You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package org.apache.catalina.servlets;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;

import org.junit.Assert;
import org.junit.Assume;
import org.junit.Test;

import static org.apache.catalina.startup.SimpleHttpClient.CRLF;
import org.apache.catalina.Context;
import org.apache.catalina.Wrapper;
import org.apache.catalina.startup.SimpleHttpClient;
import org.apache.catalina.startup.Tomcat;
import org.apache.catalina.startup.TomcatBaseTest;
import org.apache.tomcat.util.compat.JrePlatform;

/*
 * The CGI script used by these tests copies its stdin to stdout and then
 * writes a marker. It only completes once the CGI Servlet has closed the
 * script's stdin. If the CGI Servlet fails to provide (and close) stdin the
 * script - and the request processing thread waiting for it - hangs
 * indefinitely.
 */
public class TestCGIServletRequestBody extends TomcatBaseTest {

    private static final String SHELL = "/bin/sh";
    private static final String SCRIPT_NAME = "echo-stdin.sh";
    private static final String EOF_MARKER = "[stdin-eof]";
    private static final String BODY = "cgi-request-body-payload";

    // Long enough not to fail on a slow system but short enough that a hung
    // CGI script fails the test rather than the build.
    private static final int SO_TIMEOUT_MS = 30000;


    @Test
    public void testChunkedPostBody() throws Exception {
        // No Content-Length header so CONTENT_LENGTH is blank for the script
        String request =
                "POST /cgi/" + SCRIPT_NAME + " HTTP/1.1" + CRLF +
                "Host: localhost" + CRLF +
                "Transfer-Encoding: chunked" + CRLF +
                "Connection: close" + CRLF +
                CRLF +
                Integer.toHexString(BODY.length()) + CRLF +
                BODY + CRLF +
                "0" + CRLF +
                CRLF;

        String responseBody = doRequest(request);

        Assert.assertTrue(responseBody, responseBody.contains(BODY));
        Assert.assertTrue(responseBody, responseBody.contains(EOF_MARKER));
    }


    @Test
    public void testContentLengthPostBody() throws Exception {
        String request =
                "POST /cgi/" + SCRIPT_NAME + " HTTP/1.1" + CRLF +
                "Host: localhost" + CRLF +
                "Content-Length: " + BODY.length() + CRLF +
                "Connection: close" + CRLF +
                CRLF +
                BODY;

        String responseBody = doRequest(request);

        Assert.assertTrue(responseBody, responseBody.contains(BODY));
        Assert.assertTrue(responseBody, responseBody.contains(EOF_MARKER));
    }


    @Test
    public void testGetNoBody() throws Exception {
        String request =
                "GET /cgi/" + SCRIPT_NAME + " HTTP/1.1" + CRLF +
                "Host: localhost" + CRLF +
                "Connection: close" + CRLF +
                CRLF;

        String responseBody = doRequest(request);

        Assert.assertFalse(responseBody, responseBody.contains(BODY));
        Assert.assertTrue(responseBody, responseBody.contains(EOF_MARKER));
    }


    private String doRequest(String request) throws Exception {
        Assume.assumeFalse("The test CGI script requires a POSIX shell", JrePlatform.IS_WINDOWS);
        File shell = new File(SHELL);
        Assume.assumeTrue("The test CGI script requires " + SHELL, shell.canExecute());

        File appDir = new File(getTemporaryDirectory(), "cgi-request-body");
        File cgiDir = new File(appDir, "WEB-INF/cgi");
        Assert.assertTrue(cgiDir.mkdirs() || cgiDir.isDirectory());
        addDeleteOnTearDown(appDir);

        String script =
                "printf 'Content-Type: text/plain\\n\\n'\n" +
                "cat\n" +
                "printf '%s\\n' '" + EOF_MARKER + "'\n";
        Files.write(new File(cgiDir, SCRIPT_NAME).toPath(), script.getBytes(StandardCharsets.US_ASCII));

        Tomcat tomcat = getTomcatInstance();

        Context ctxt = tomcat.addContext("", appDir.getAbsolutePath());
        // The CGI Servlet is a restricted class
        ctxt.setPrivileged(true);
        Wrapper cgiServlet = Tomcat.addServlet(ctxt, "cgi", CGIServlet.class.getName());
        cgiServlet.addInitParameter("executable", shell.getAbsolutePath());
        cgiServlet.addInitParameter("cgiPathPrefix", "WEB-INF/cgi");
        cgiServlet.addInitParameter("passShellEnvironment", "true");
        ctxt.addServletMappingDecoded("/cgi/*", "cgi");

        tomcat.start();

        CGIClient client = new CGIClient(getPort());
        client.setRequest(new String[] { request });
        client.connect(10000, SO_TIMEOUT_MS);
        try {
            client.processRequest(true);
        } finally {
            client.disconnect();
        }

        Assert.assertTrue(client.getResponseLine(), client.isResponse200());

        return client.getResponseBody();
    }


    private static class CGIClient extends SimpleHttpClient {

        CGIClient(int port) {
            setPort(port);
        }

        @Override
        public boolean isResponseBodyOK() {
            return true;
        }
    }
}
