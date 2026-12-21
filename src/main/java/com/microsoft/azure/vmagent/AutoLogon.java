package com.microsoft.azure.vmagent;

import com.cloudbees.plugins.credentials.CredentialsMatchers;
import com.cloudbees.plugins.credentials.CredentialsProvider;
import com.cloudbees.plugins.credentials.common.StandardUsernameCredentials;
import com.cloudbees.plugins.credentials.common.StandardUsernamePasswordCredentials;
import hudson.Extension;
import hudson.RelativePath;
import hudson.Util;
import hudson.security.ACL;
import hudson.util.FormValidation;
import java.util.List;
import jenkins.model.Jenkins;
import hudson.model.Describable;
import hudson.model.Descriptor;
import org.kohsuke.stapler.DataBoundConstructor;
import org.kohsuke.stapler.DataBoundSetter;
import org.kohsuke.stapler.QueryParameter;
import org.kohsuke.stapler.verb.POST;

import java.io.Serializable;

public class AutoLogon implements Describable<AutoLogon>, Serializable {

    private static final long serialVersionUID = 1L;

    private String script;

    @DataBoundConstructor
    public AutoLogon() {
    }

    public String getScript() {
        return script;
    }

    @DataBoundSetter
    public void setScript(String script) {
        this.script = script;
    }

    @Extension
    public static final class DescriptorImpl extends Descriptor<AutoLogon> {

        /**
         * Auto-logon needs the admin password, so it fails at provisioning with SSH key admin credentials.
         */
        @POST
        public FormValidation doCheckScript(@RelativePath("../..") @QueryParameter String credentialsId) {
            if (!Jenkins.get().hasPermission(Jenkins.ADMINISTER) || Util.fixEmpty(credentialsId) == null) {
                return FormValidation.ok();
            }
            StandardUsernameCredentials credentials = CredentialsMatchers.firstOrNull(
                    CredentialsProvider.lookupCredentialsInItemGroup(StandardUsernameCredentials.class,
                            Jenkins.get(), ACL.SYSTEM2, List.of()),
                    CredentialsMatchers.withId(credentialsId));
            if (credentials != null && !(credentials instanceof StandardUsernamePasswordCredentials)) {
                return FormValidation.error(Messages.WindowsOSConfiguration_AutoLogonNeedsPassword());
            }
            return FormValidation.ok();
        }
    }
}
