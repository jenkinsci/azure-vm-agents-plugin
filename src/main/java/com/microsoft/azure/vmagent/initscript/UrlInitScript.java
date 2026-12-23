package com.microsoft.azure.vmagent.initscript;

import com.microsoft.azure.vmagent.util.InitScriptFetcher;
import edu.umd.cs.findbugs.annotations.CheckForNull;
import hudson.Extension;
import hudson.Util;
import hudson.util.FormValidation;
import hudson.util.ListBoxModel;
import java.io.IOException;
import java.util.Objects;
import jenkins.model.Jenkins;
import org.jenkinsci.Symbol;
import org.kohsuke.stapler.DataBoundConstructor;
import org.kohsuke.stapler.DataBoundSetter;
import org.kohsuke.stapler.QueryParameter;
import org.kohsuke.stapler.verb.POST;

/**
 * A script fetched over HTTPS for each deployment, such as from a Git repository, so that it can be kept and
 * reviewed with other code.
 */
public class UrlInitScript extends InitScriptSource {

    private static final long serialVersionUID = 1L;

    private final String url;

    private String credentialsId;

    @DataBoundConstructor
    public UrlInitScript(String url) {
        this.url = Util.fixEmptyAndTrim(url);
    }

    public String getUrl() {
        return url;
    }

    @CheckForNull
    public String getCredentialsId() {
        return credentialsId;
    }

    @DataBoundSetter
    public void setCredentialsId(String credentialsId) {
        this.credentialsId = Util.fixEmptyAndTrim(credentialsId);
    }

    @Override
    public String getScript() throws IOException {
        if (url == null) {
            throw new IOException("The initialization script has no URL");
        }
        return InitScriptFetcher.fetch(url, credentialsId);
    }

    @Override
    public boolean equals(Object o) {
        return o instanceof UrlInitScript other && Objects.equals(url, other.url)
                && Objects.equals(credentialsId, other.credentialsId);
    }

    @Override
    public int hashCode() {
        return Objects.hash(url, credentialsId);
    }

    @Extension(ordinal = 1)
    @Symbol("remote")
    public static class DescriptorImpl extends InitScriptSourceDescriptor {

        @Override
        public String getDisplayName() {
            return "Script from a URL";
        }

        @POST
        public ListBoxModel doFillCredentialsIdItems(@QueryParameter String credentialsId,
                                                     @QueryParameter String url) {
            return InitScriptFetcher.credentialItems(credentialsId, url);
        }

        @POST
        public FormValidation doCheckUrl(@QueryParameter String value, @QueryParameter String credentialsId) {
            return Jenkins.get().hasPermission(Jenkins.ADMINISTER)
                    ? InitScriptFetcher.check(value, credentialsId) : FormValidation.ok();
        }
    }
}
