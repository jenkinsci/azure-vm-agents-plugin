package com.microsoft.azure.vmagent.util;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.is;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.cloudbees.plugins.credentials.CredentialsProvider;
import com.cloudbees.plugins.credentials.CredentialsScope;
import com.cloudbees.plugins.credentials.impl.UsernamePasswordCredentialsImpl;
import com.microsoft.azure.vmagent.AzureVMAgentTemplate;
import com.microsoft.azure.vmagent.exceptions.AzureCloudException;
import com.sun.net.httpserver.HttpServer;
import hudson.util.Secret;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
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

    @Test
    void theTemplateRunsTheFetchedScriptInPlaceOfItsOwn(JenkinsRule j) throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/init.sh", exchange -> {
            byte[] body = "echo fetched".getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });
        server.start();
        try {
            String base = "http://127.0.0.1:" + server.getAddress().getPort();
            AzureVMAgentTemplate template = new AzureVMAgentTemplate("t", "UK South", "Standard_D2s_v5", "admin",
                    new com.microsoft.azure.vmagent.image.BuiltInImage(Constants.UBUNTU_2404_LTS));

            assertThat(template.resolveInitScript("echo inline"), is("echo inline"));

            template.setInitScriptUrl(base + "/init.sh");
            assertThat(template.resolveInitScript("echo inline"), is("echo fetched"));

            template.setInitScriptUrl(base + "/missing.sh");
            AzureCloudException e = assertThrows(AzureCloudException.class,
                    () -> template.resolveInitScript("echo inline"));
            assertThat(e.getMessage(), containsString("404"));

            CredentialsProvider.lookupStores(j.jenkins).iterator().next().addCredentials(
                    com.cloudbees.plugins.credentials.domains.Domain.global(),
                    new StringCredentialsImpl(CredentialsScope.GLOBAL, "token", null, Secret.fromString("s3cret")));
            template.setInitScriptUrl(base + "/init.sh");
            template.setInitScriptCredentialsId("token");
            assertThrows(AzureCloudException.class, () -> template.resolveInitScript("echo inline"));
        } finally {
            server.stop(0);
        }
    }
}
