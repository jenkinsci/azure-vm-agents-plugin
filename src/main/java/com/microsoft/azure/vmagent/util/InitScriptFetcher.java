package com.microsoft.azure.vmagent.util;

import static java.net.HttpURLConnection.HTTP_OK;

import com.cloudbees.plugins.credentials.CredentialsProvider;
import com.cloudbees.plugins.credentials.common.StandardCredentials;
import com.cloudbees.plugins.credentials.common.StandardUsernamePasswordCredentials;
import com.cloudbees.plugins.credentials.domains.DomainRequirement;
import com.cloudbees.plugins.credentials.domains.URIRequirementBuilder;
import com.microsoft.azure.vmagent.AzureVMAgentTemplate;
import com.microsoft.azure.vmagent.AzureVMCloud;
import com.microsoft.azure.vmagent.BuiltInImages;
import com.microsoft.azure.vmagent.Messages;
import com.microsoft.azure.vmagent.image.BuiltInImage;
import com.microsoft.azure.vmagent.exceptions.AzureCloudException;
import com.microsoft.azure.vmagent.initscript.InitScriptSource;
import edu.umd.cs.findbugs.annotations.CheckForNull;
import hudson.ProxyConfiguration;
import hudson.Util;
import hudson.util.FormValidation;
import hudson.util.ListBoxModel;
import com.cloudbees.plugins.credentials.common.StandardListBoxModel;
import hudson.security.ACL;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.net.URI;
import java.net.URISyntaxException;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Base64;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import jenkins.model.Jenkins;
import org.jenkinsci.plugins.plaincredentials.StringCredentials;

/**
 * Fetches an initialization script kept outside Jenkins, such as in a GitHub repository, so that it can be
 * changed without changing the template. The script is fetched by Jenkins and sent to the agents as an inline
 * script is, so the credential used to fetch it never leaves Jenkins.
 */
public final class InitScriptFetcher {

    private static final Duration TIMEOUT = Duration.ofSeconds(30);
    /** Far more than any initialization script, so that a wrong URL can't fill the controller's memory. */
    static final int MAX_SIZE = 1024 * 1024;

    private InitScriptFetcher() {
    }

    /**
     * @param url the script, for example {@code https://raw.githubusercontent.com/org/repo/main/init.sh}
     * @param credentialsId a secret text credential, sent as a bearer token, or a username and password, sent as
     *     basic authentication; null for none
     * @return the script
     * @throws IOException if it can't be fetched
     */
    public static String fetch(String url, String credentialsId) throws IOException {
        StandardCredentials credentials = credentials(credentialsId, url);
        URI uri = uri(url, credentials);
        url = display(uri);
        HttpClient client = client();
        try {
            if (credentials != null && client.authenticator().isPresent()) {
                // Java doesn't send an Authorization header of the request's own when the client logs in to the proxy
                throw new IOException("Could not fetch the initialization script from " + url + " with credentials:"
                        + " Jenkins's HTTP proxy has a user name and password, and Java then doesn't send other"
                        + " credentials");
            }
            return fetch(client, request(uri, credentials), url);
        } finally {
            // all of the response has been read, or given up on: its threads and connections are not needed
            client.shutdownNow();
        }
    }

    private static String fetch(HttpClient client, HttpRequest request, String url) throws IOException {
        try {
            HttpResponse<InputStream> response;
            try {
                response = client.send(request, HttpResponse.BodyHandlers.ofInputStream());
            } catch (IOException | IllegalArgumentException e) {
                // such as a connection failure, whose message can be empty and doesn't name the URL; or a redirect
                // to a URL that isn't valid, which the message may show with a token, so it isn't kept as the cause
                throw new IOException("Could not fetch the initialization script from " + url + ": "
                        + withoutSecrets(e.toString()));
            }
            try (InputStream body = response.body()) {
                if (response.statusCode() != HTTP_OK) {
                    throw new IOException("Fetching the initialization script from " + url + " returned HTTP "
                            + response.statusCode());
                }
                byte[] script;
                try {
                    script = readBody(body, TIMEOUT);
                } catch (IOException e) {
                    throw new IOException("Could not read the initialization script from " + url + ": " + e, e);
                }
                if (script.length > MAX_SIZE) {
                    throw new IOException("The initialization script at " + url + " is larger than "
                            + MAX_SIZE + " bytes");
                }
                return decode(script, url);
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException("Interrupted fetching the initialization script from " + url, e);
        }
    }

    /**
     * @return the client that fetches scripts: Java follows up to 5 redirects, but not from HTTPS to HTTP, and
     *         doesn't send the credentials to another host
     */
    static HttpClient client() {
        return ProxyConfiguration.newHttpClientBuilder()
                .connectTimeout(TIMEOUT)
                .followRedirects(HttpClient.Redirect.NORMAL)
                .build();
    }

    /**
     * @return the message, with the user information of the URLs in it, and what follows a query or fragment, left
     *         out
     */
    static String withoutSecrets(String message) {
        // to the end of the line: a URL that isn't valid can have spaces and quotes in it
        return message.replaceAll("://[^/@\\n]*@", "://").replaceAll("([?#]).*", "$1...");
    }

    /**
     * @return the URL without its query, fragment and user information, such as a SAS token, to put in messages
     */
    static String display(URI uri) {
        String host = uri.getHost() == null ? "" : uri.getHost();
        return uri.getScheme() + "://" + host + (uri.getPort() == -1 ? "" : ":" + uri.getPort())
                + (uri.getRawPath() == null ? "" : uri.getRawPath());
    }

    /**
     * Reads up to one byte more than {@link #MAX_SIZE}, within the timeout: the request's timeout only covers the
     * response headers, so a server that stalls while sending the body would otherwise hold provisioning up.
     */
    static byte[] readBody(InputStream body, Duration timeout) throws IOException {
        Future<byte[]> read = AzureVMCloud.getThreadPool().submit(() -> body.readNBytes(MAX_SIZE + 1));
        try {
            return read.get(timeout.toMillis(), TimeUnit.MILLISECONDS);
        } catch (TimeoutException e) {
            read.cancel(true);
            body.close();
            throw new IOException("Timed out reading the initialization script", e);
        } catch (ExecutionException e) {
            throw e.getCause() instanceof IOException io ? io : new IOException(e.getCause());
        } catch (InterruptedException e) {
            read.cancel(true);
            Thread.currentThread().interrupt();
            throw new IOException("Interrupted reading the initialization script", e);
        }
    }

    /**
     * @return the script as UTF-8 text, without a byte order mark
     * @throws IOException if it isn't UTF-8, such as a PowerShell script saved as UTF-16, which would reach the agent
     *     garbled
     */
    static String decode(byte[] script, String url) throws IOException {
        try {
            String text = StandardCharsets.UTF_8.newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(script))
                    .toString();
            // such as a script saved as UTF-16 without a byte order mark, whose ASCII is also valid UTF-8
            if (text.indexOf('\0') >= 0) {
                throw new IOException("The initialization script at " + url
                        + " contains NUL characters, as a script saved as UTF-16 does: save it as UTF-8");
            }
            return text.startsWith("\uFEFF") ? text.substring(1) : text;
        } catch (CharacterCodingException e) {
            throw new IOException("The initialization script at " + url + " isn't UTF-8 text: save it as UTF-8",
                    e);
        }
    }

    /**
     * @return the template's own init script, from its source: fetched by a source that fetches it; null if it has
     *     none
     * @throws AzureCloudException if it can't be fetched
     */
    public static String templateScript(AzureVMAgentTemplate template) throws AzureCloudException {
        InitScriptSource source = template.getInitScript();
        try {
            return source == null ? null : source.getScript();
        } catch (IOException e) {
            throw AzureCloudException.create(e.getMessage(), e);
        }
    }

    /**
     * The initialization script for a new agent of the template, from its source: fetched for each deployment by a
     * source that fetches it, so that every agent gets the current version; after the tools a built-in image
     * installs.
     *
     * @throws AzureCloudException if it can't be fetched
     */
    public static String forAgent(AzureVMAgentTemplate template) throws AzureCloudException {
        return forAgent(template, templateScript(template));
    }

    /**
     * @param script the script of the template's source, see {@link #templateScript}
     * @return the script the template's agents run, with the setup of a built-in image first
     */
    public static String forAgent(AzureVMAgentTemplate template, @CheckForNull String script) {
        return template.getImage() instanceof BuiltInImage builtIn
                ? BuiltInImages.initScript(template, builtIn, script) : script;
    }

    /**
     * @return whether the template's script is fetched, rather than kept in the template
     */
    public static boolean isFetched(AzureVMAgentTemplate template) {
        InitScriptSource source = template.getInitScript();
        return source != null && source.getInlineScript() == null;
    }

    /**
     * @return the credentials the template form offers to fetch the script with
     */
    public static ListBoxModel credentialItems(String current, @CheckForNull String url) {
        StandardListBoxModel model = new StandardListBoxModel();
        Jenkins context = Jenkins.get();
        if (!context.hasPermission(Jenkins.ADMINISTER)) {
            return model.includeCurrentValue(current);
        }
        return model
                .includeEmptyValue()
                .includeAs(ACL.SYSTEM2, context, StringCredentials.class, requirements(url))
                .includeAs(ACL.SYSTEM2, context, StandardUsernamePasswordCredentials.class, requirements(url))
                .includeCurrentValue(current);
    }

    /**
     * Checks the URL in the template form: credentials are only sent over HTTPS.
     */
    public static FormValidation check(String value, String credentialsId) {
        if (Util.fixEmptyAndTrim(value) == null) {
            return FormValidation.error(Messages.Init_Script_Url_Required());
        }
        String url = value.trim().toLowerCase(Locale.ROOT);
        try {
            if (new URI(value.trim()).getHost() == null) {
                return FormValidation.error(Messages.Init_Script_Url_Invalid());
            }
        } catch (URISyntaxException e) {
            return FormValidation.error(Messages.Init_Script_Url_Invalid());
        }
        if (url.startsWith("https://")) {
            return FormValidation.ok();
        }
        if (url.startsWith("http://") && Util.fixEmptyAndTrim(credentialsId) == null) {
            return FormValidation.warning(Messages.Init_Script_Url_Not_Https());
        }
        return FormValidation.error(Messages.Init_Script_Url_Invalid());
    }

    /**
     * @return the URL, refusing one that can't be fetched, or that would send a credential other than over HTTPS
     */
    static URI uri(String url, StandardCredentials credentials) throws IOException {
        URI uri;
        try {
            uri = new URI(url.trim());
        } catch (URISyntaxException e) {
            // the whole URL can hold a secret, such as a SAS token, so the exception, which holds it, isn't kept
            throw new IOException("The initialization script URL is not valid: " + e.getReason());
        }
        String scheme = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase(Locale.ROOT);
        if (!scheme.equals("https") && !(scheme.equals("http") && credentials == null)) {
            throw new IOException("The initialization script URL must use HTTPS"
                    + (scheme.equals("http") ? " to send a credential" : "") + ": " + display(uri));
        }
        if (uri.getHost() == null) {
            throw new IOException("The initialization script URL has no host: " + display(uri));
        }
        return uri;
    }

    /**
     * Builds the request, refusing to send a credential other than over HTTPS.
     */
    static HttpRequest request(String url, StandardCredentials credentials) throws IOException {
        return request(uri(url, credentials), credentials);
    }

    private static HttpRequest request(URI uri, StandardCredentials credentials) throws IOException {
        if (credentials != null && !"https".equalsIgnoreCase(uri.getScheme())) {
            throw new IOException("The initialization script URL must use HTTPS to send a credential: "
                    + display(uri));
        }
        HttpRequest.Builder builder = HttpRequest.newBuilder(uri).timeout(TIMEOUT).GET();
        try {
            if (credentials instanceof StringCredentials token) {
                // a pasted token often ends with a new line
                builder.header("Authorization", "Bearer " + token.getSecret().getPlainText().trim());
            } else if (credentials instanceof StandardUsernamePasswordCredentials password) {
                String pair = password.getUsername() + ":" + password.getPassword().getPlainText();
                builder.header("Authorization",
                        "Basic " + Base64.getEncoder().encodeToString(pair.getBytes(StandardCharsets.UTF_8)));
            } else if (credentials != null) {
                throw new IOException("The credentials " + credentials.getId() + " to fetch the initialization "
                        + "script with must be secret text, or a username and password");
            }
        } catch (IllegalArgumentException e) {
            // its message can hold the header's value: the secret is not passed on
            throw new IOException("The credentials " + credentials.getId() + " can't be sent in an HTTP header, "
                    + "such as a token with a space or a line break inside it");
        }
        return builder.build();
    }

    /**
     * @return the requirements of the URL, so that credentials in a domain of other hosts aren't offered or sent
     */
    private static List<DomainRequirement> requirements(@CheckForNull String url) {
        String trimmed = Util.fixEmptyAndTrim(url);
        if (trimmed == null) {
            return List.of();
        }
        try {
            return URIRequirementBuilder.fromUri(trimmed).build();
        } catch (IllegalArgumentException e) {
            return List.of();
        }
    }

    private static StandardCredentials credentials(String credentialsId, String url) throws IOException {
        if (credentialsId == null || credentialsId.isBlank()) {
            return null;
        }
        StandardCredentials credentials = CredentialsProvider.findCredentialByIdInItemGroup(credentialsId,
                StandardCredentials.class, Jenkins.get(), ACL.SYSTEM2, requirements(url));
        if (credentials == null) {
            throw new IOException("Could not find the credentials " + credentialsId
                    + " to fetch the initialization script with");
        }
        return credentials;
    }
}
