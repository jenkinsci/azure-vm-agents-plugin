package com.microsoft.azure.vmagent.os;

import com.cloudbees.plugins.credentials.common.StandardListBoxModel;
import com.cloudbees.plugins.credentials.common.StandardUsernamePasswordCredentials;
import com.microsoft.azure.vmagent.Messages;
import hudson.Extension;
import hudson.Util;
import hudson.model.AbstractDescribableImpl;
import hudson.model.Descriptor;
import hudson.security.ACL;
import hudson.util.FormValidation;
import hudson.util.ListBoxModel;
import java.io.Serializable;
import java.util.Objects;
import jenkins.model.Jenkins;
import org.kohsuke.stapler.DataBoundConstructor;
import org.kohsuke.stapler.DataBoundSetter;
import org.kohsuke.stapler.QueryParameter;
import org.kohsuke.stapler.verb.POST;

/**
 * Joins Windows agents to an Active Directory domain, with the Azure {@code JsonADDomainExtension}.
 */
public class DomainJoin extends AbstractDescribableImpl<DomainJoin> implements Serializable {

    private static final long serialVersionUID = 1L;

    private final String domainName;

    private final String credentialsId;

    private String ouPath;

    @DataBoundConstructor
    public DomainJoin(String domainName, String credentialsId) {
        this.domainName = Util.fixEmptyAndTrim(domainName);
        this.credentialsId = Util.fixEmpty(credentialsId);
    }

    public String getDomainName() {
        return domainName;
    }

    /**
     * @return the id of the username / password credentials used to join the domain
     */
    public String getCredentialsId() {
        return credentialsId;
    }

    /**
     * @return the organizational unit the computer account is created in, or null for the default one
     */
    public String getOuPath() {
        return ouPath;
    }

    @DataBoundSetter
    public void setOuPath(String ouPath) {
        this.ouPath = Util.fixEmptyAndTrim(ouPath);
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) {
            return true;
        }
        if (o == null || getClass() != o.getClass()) {
            return false;
        }
        DomainJoin that = (DomainJoin) o;
        return Objects.equals(domainName, that.domainName)
                && Objects.equals(credentialsId, that.credentialsId)
                && Objects.equals(ouPath, that.ouPath);
    }

    @Override
    public int hashCode() {
        return Objects.hash(domainName, credentialsId, ouPath);
    }

    @Extension
    public static class DescriptorImpl extends Descriptor<DomainJoin> {

        @POST
        public FormValidation doCheckDomainName(@QueryParameter String value) {
            if (!Jenkins.get().hasPermission(Jenkins.ADMINISTER)) {
                return FormValidation.ok();
            }
            if (Util.fixEmptyAndTrim(value) == null) {
                return FormValidation.error(Messages.DomainJoin_DomainNameRequired());
            }
            return FormValidation.ok();
        }

        @POST
        public FormValidation doCheckCredentialsId(@QueryParameter String value) {
            if (!Jenkins.get().hasPermission(Jenkins.ADMINISTER)) {
                return FormValidation.ok();
            }
            if (Util.fixEmpty(value) == null) {
                return FormValidation.error(Messages.DomainJoin_CredentialsRequired());
            }
            return FormValidation.ok();
        }

        @POST
        public ListBoxModel doFillCredentialsIdItems(@QueryParameter String credentialsId) {
            StandardListBoxModel model = new StandardListBoxModel();
            Jenkins context = Jenkins.get();
            if (!context.hasPermission(Jenkins.ADMINISTER)) {
                return model.includeCurrentValue(credentialsId);
            }
            return model
                    .includeEmptyValue()
                    .includeAs(ACL.SYSTEM, context, StandardUsernamePasswordCredentials.class);
        }
    }
}
