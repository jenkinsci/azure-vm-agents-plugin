package com.microsoft.azure.vmagent.util;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.is;
import static org.hamcrest.Matchers.not;
import static org.hamcrest.Matchers.nullValue;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.cloudbees.plugins.credentials.CredentialsProvider;
import com.cloudbees.plugins.credentials.CredentialsScope;
import com.cloudbees.plugins.credentials.impl.UsernamePasswordCredentialsImpl;
import com.microsoft.azure.vmagent.AzureVMAgentTemplate;
import com.microsoft.azure.vmagent.initscript.InlineInitScript;
import com.microsoft.azure.vmagent.initscript.UrlInitScript;
import com.microsoft.azure.vmagent.exceptions.AzureCloudException;
import com.sun.net.httpserver.HttpServer;
import hudson.util.FormValidation;
import hudson.util.Secret;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Optional;
import org.jenkinsci.plugins.plaincredentials.impl.StringCredentialsImpl;
import org.junit.jupiter.api.Test;
import org.jvnet.hudson.test.JenkinsRule;
import org.jvnet.hudson.test.junit.jupiter.WithJenkins;

@WithJenkins
class InitScriptFetcherTest {

    @Test
    void aTokenIsSentAsABearerTokenAndAPasswordAsBasicAuthentication(JenkinsRule j) throws Exception {
        var token = new StringCredentialsImpl(CredentialsScope.GLOBAL, "token", null, Secret.fromString("s3cret"));
        var password = new UsernamePasswordCredentialsImpl(CredentialsScope.GLOBAL, "pw", null, "me", "pass");

        assertThat(InitScriptFetcher.request("https://example.com/init.sh", token).headers()
                .firstValue("Authorization"), is(Optional.of("Bearer s3cret")));
        assertThat(InitScriptFetcher.request("https://example.com/init.sh", password).headers()
                .firstValue("Authorization"), is(Optional.of("Basic bWU6cGFzcw==")));
        assertThat(InitScriptFetcher.request("https://example.com/init.sh", null).headers()
                .firstValue("Authorization"), is(Optional.empty()));
    }

    @Test
    void credentialsAreOnlySentOverHttps(JenkinsRule j) {
        var token = new StringCredentialsImpl(CredentialsScope.GLOBAL, "token", null, Secret.fromString("s3cret"));

        assertThrows(IOException.class, () -> InitScriptFetcher.request("http://example.com/init.sh", token));
        assertThrows(IOException.class, () -> InitScriptFetcher.request("file:///etc/passwd", null));
    }

    private static HttpServer server(byte[] body) throws IOException {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/init.sh", exchange -> {
            exchange.sendResponseHeaders(200, body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });
        server.start();
        return server;
    }

    @Test
    void theTemplateRunsTheFetchedScriptInPlaceOfItsOwn(JenkinsRule j) throws Exception {
        HttpServer server = server("echo fetched".getBytes(StandardCharsets.UTF_8));
        try {
            String base = "http://127.0.0.1:" + server.getAddress().getPort();
            AzureVMAgentTemplate template = new AzureVMAgentTemplate("t", "UK South", "Standard_D2s_v5", "admin",
                    new com.microsoft.azure.vmagent.image.BuiltInImage(Constants.UBUNTU_2404_LTS));
            template.setInitScriptSource(new InlineInitScript("echo inline"));
            String builtIn = InitScriptFetcher.forAgent(template);
            assertThat(builtIn, containsString("echo inline"));

            template.setInitScriptSource(new UrlInitScript(base + "/init.sh"));
            // the built-in image still installs its tools first
            assertThat(InitScriptFetcher.forAgent(template),
                    is(builtIn.replace("echo inline", "echo fetched")));

            template.setInitScriptSource(new UrlInitScript(base + "/missing.sh"));
            AzureCloudException e = assertThrows(AzureCloudException.class,
                    () -> InitScriptFetcher.forAgent(template));
            assertThat(e.getMessage(), containsString("404"));

            CredentialsProvider.lookupStores(j.jenkins).iterator().next().addCredentials(
                    com.cloudbees.plugins.credentials.domains.Domain.global(),
                    new StringCredentialsImpl(CredentialsScope.GLOBAL, "token", null, Secret.fromString("s3cret")));
            UrlInitScript withToken = new UrlInitScript(base + "/init.sh");
            withToken.setCredentialsId("token");
            template.setInitScriptSource(withToken);
            assertThrows(AzureCloudException.class, () -> InitScriptFetcher.forAgent(template));
        } finally {
            server.stop(0);
        }
    }

    @Test
    void aScriptLargerThanTheLimitIsRefused(JenkinsRule j) throws Exception {
        HttpServer server = server(new byte[InitScriptFetcher.MAX_SIZE + 1]);
        try {
            IOException e = assertThrows(IOException.class, () -> InitScriptFetcher.fetch(
                    "http://127.0.0.1:" + server.getAddress().getPort() + "/init.sh", null));
            assertThat(e.getMessage(), containsString("larger than"));
        } finally {
            server.stop(0);
        }
    }

    @Test
    void aBodyThatStallsIsGivenUpOn() throws Exception {
        java.io.PipedOutputStream writer = new java.io.PipedOutputStream();
        java.io.PipedInputStream stalled = new java.io.PipedInputStream(writer);
        writer.write("echo partial".getBytes(StandardCharsets.UTF_8));

        IOException e = assertThrows(IOException.class,
                () -> InitScriptFetcher.readBody(stalled, java.time.Duration.ofMillis(200)));

        assertThat(e.getMessage(), containsString("Timed out"));
        writer.close();
    }

    @Test
    void aScriptThatIsNotUtf8IsRefused() throws Exception {
        byte[] utf16 = "\uFEFFWrite-Output 'hi'".getBytes(StandardCharsets.UTF_16LE);

        IOException e = assertThrows(IOException.class,
                () -> InitScriptFetcher.decode(utf16, "https://example.com/init.ps1"));

        assertThat(e.getMessage(), containsString("isn't UTF-8"));
        // a UTF-8 byte order mark is dropped
        assertThat(InitScriptFetcher.decode("\uFEFFecho hi".getBytes(StandardCharsets.UTF_8), "url"), is("echo hi"));
    }

    @Test
    void aTokenIsTrimmedAndOneThatCantBeAHeaderIsNotShown(JenkinsRule j) throws Exception {
        var pasted = new StringCredentialsImpl(CredentialsScope.GLOBAL, "pasted", null, Secret.fromString("s3cret\n"));
        assertThat(InitScriptFetcher.request("https://example.com/init.sh", pasted).headers()
                .firstValue("Authorization").orElseThrow(), is("Bearer s3cret"));

        var broken = new StringCredentialsImpl(CredentialsScope.GLOBAL, "broken", null,
                Secret.fromString("s3c\nret"));
        IOException e = assertThrows(IOException.class,
                () -> InitScriptFetcher.request("https://example.com/init.sh", broken));
        assertThat(e.getMessage(), not(containsString("s3c")));
        assertThat(e.getCause() == null, is(true));
    }

    @Test
    void otherKindsOfCredentialsAreRefused(JenkinsRule j) {
        var certificate = org.mockito.Mockito.mock(com.cloudbees.plugins.credentials.common.StandardCredentials.class);
        org.mockito.Mockito.when(certificate.getId()).thenReturn("cert");

        IOException e = assertThrows(IOException.class,
                () -> InitScriptFetcher.request("https://example.com/init.sh", certificate));

        assertThat(e.getMessage(), containsString("secret text"));
    }

    @Test
    void aUtf16ScriptWithoutAByteOrderMarkIsRefused() {
        byte[] utf16 = "echo hi".getBytes(StandardCharsets.UTF_16LE);

        IOException e = assertThrows(IOException.class, () -> InitScriptFetcher.decode(utf16, "url"));

        assertThat(e.getMessage(), containsString("NUL"));
    }

    @Test
    void aConnectionFailureNamesTheUrl(JenkinsRule j) {
        IOException e = assertThrows(IOException.class,
                () -> InitScriptFetcher.fetch("http://127.0.0.1:1/init.sh", null));

        assertThat(e.getMessage(), containsString("http://127.0.0.1:1/init.sh"));
    }

    @Test
    void redirectsAreFollowed(JenkinsRule j) throws Exception {
        HttpServer server = server("echo moved".getBytes(StandardCharsets.UTF_8));
        server.createContext("/old.sh", exchange -> {
            exchange.getResponseHeaders().add("Location", "/init.sh");
            exchange.sendResponseHeaders(302, -1);
            exchange.close();
        });
        try {
            assertThat(InitScriptFetcher.fetch("http://127.0.0.1:" + server.getAddress().getPort() + "/old.sh",
                    null), is("echo moved"));
        } finally {
            server.stop(0);
        }
    }

    @Test
    void redirectsToAUrlThatCantBeFetchedAreRefusedWithoutShowingIt(JenkinsRule j) throws Exception {
        HttpServer server = server(new byte[0]);
        List<String> locations = List.of("https:///init.sh?sig=s3cret", "file:///etc/init.sh?sig=s3cret",
                "https://host/a b?sig=s3cret");
        for (int i = 0; i < locations.size(); i++) {
            String location = locations.get(i);
            server.createContext("/old" + i + ".sh", exchange -> {
                exchange.getResponseHeaders().add("Location", location);
                exchange.sendResponseHeaders(302, -1);
                exchange.close();
            });
            String url = "http://127.0.0.1:" + server.getAddress().getPort() + "/old" + i + ".sh";
            IOException e = assertThrows(IOException.class, () -> InitScriptFetcher.fetch(url, null));
            assertThat(e.getMessage(), containsString("was redirected to"));
            for (Throwable t = e; t != null; t = t.getCause()) {
                assertThat(String.valueOf(t), not(containsString("s3cret")));
            }
        }
        server.stop(0);
        IOException e = assertThrows(IOException.class, () -> InitScriptFetcher.uri("https://host/a b?sig=s3cret",
                null));
        assertThat(e.getCause(), is(nullValue()));
        assertThat(e.getMessage(), not(containsString("s3cret")));
    }

    @Test
    void credentialsAreOnlyKeptForRedirectsToTheSameHost() throws Exception {
        URI from = new URI("https://raw.example.com/org/init.sh");

        assertThat(InitScriptFetcher.sameOrigin(from, new URI("https://RAW.example.com:443/other.sh")), is(true));
        assertThat(InitScriptFetcher.sameOrigin(from, new URI("https://objects.example.net/init.sh")), is(false));
        assertThat(InitScriptFetcher.sameOrigin(from, new URI("https://raw.example.com:8443/init.sh")), is(false));
        assertThat(InitScriptFetcher.sameOrigin(from, new URI("http://raw.example.com/init.sh")), is(false));
    }

    @Test
    void messagesDoNotShowATokenInTheUrl(JenkinsRule j) throws Exception {
        HttpServer server = server(new byte[0]);
        try {
            String url = "http://127.0.0.1:" + server.getAddress().getPort() + "/missing.sh?sv=2024&sig=s3cret";
            IOException e = assertThrows(IOException.class, () -> InitScriptFetcher.fetch(url, null));

            assertThat(e.getMessage(), containsString("/missing.sh returned HTTP 404"));
            assertThat(e.getMessage(), not(containsString("s3cret")));
        } finally {
            server.stop(0);
        }
        assertThat(InitScriptFetcher.display(new URI("https://me:pw@store.example.com/c/init.sh?sig=s3cret#x")),
                is("https://store.example.com/c/init.sh"));
    }

    @Test
    void urlsThatCannotBeFetchedAreRefusedInTheForm() {
        assertThat(InitScriptFetcher.check("https:///init.sh", null).kind, is(FormValidation.Kind.ERROR));
        assertThat(InitScriptFetcher.check("https://example.com/a b", null).kind, is(FormValidation.Kind.ERROR));
        assertThat(InitScriptFetcher.check("https://example.com/init.sh", null).kind, is(FormValidation.Kind.OK));
    }
}
