package com.microsoft.azure.vmagent.os;

import com.cloudbees.plugins.credentials.common.StandardListBoxModel;
import com.cloudbees.plugins.credentials.common.StandardUsernamePasswordCredentials;
import com.microsoft.azure.vmagent.AutoLogon;
import com.microsoft.azure.vmagent.Messages;
import com.microsoft.azure.vmagent.util.Constants;
import edu.umd.cs.findbugs.annotations.NonNull;
import hudson.Extension;
import hudson.RelativePath;
import hudson.Util;
import hudson.security.ACL;
import hudson.util.FormValidation;
import hudson.util.ListBoxModel;
import java.util.List;
import java.util.Objects;
import jenkins.model.Jenkins;
import org.jenkinsci.Symbol;
import org.kohsuke.stapler.DataBoundConstructor;
import org.kohsuke.stapler.DataBoundSetter;
import org.kohsuke.stapler.QueryParameter;
import org.kohsuke.stapler.verb.POST;

/**
 * Settings that only apply to Windows agents.
 */
public class WindowsOSConfiguration extends AzureOSConfiguration {

    private static final long serialVersionUID = 1L;

    private boolean preInstallSsh = true;

    private boolean disableWindowsUpdates;

    private AutoLogon autoLogon;

    private String domainName;

    private String domainOUPath;

    private String domainJoinCredentialsId;

    private String agentServiceCredentialsId;

    @DataBoundConstructor
    public WindowsOSConfiguration() {
    }

    @Override
    public String getOsType() {
        return Constants.OS_TYPE_WINDOWS;
    }

    /**
     * Whether OpenSSH is installed on first boot so the agent can be launched over SSH.
     * Built-in and marketplace images always have it installed when the SSH launcher is used.
     */
    public boolean isPreInstallSsh() {
        return preInstallSsh;
    }

    @DataBoundSetter
    public void setPreInstallSsh(boolean preInstallSsh) {
        this.preInstallSsh = preInstallSsh;
    }

    public boolean isDisableWindowsUpdates() {
        return disableWindowsUpdates;
    }

    @DataBoundSetter
    public void setDisableWindowsUpdates(boolean disableWindowsUpdates) {
        this.disableWindowsUpdates = disableWindowsUpdates;
    }

    public AutoLogon getAutoLogon() {
        return autoLogon;
    }

    @DataBoundSetter
    public void setAutoLogon(AutoLogon autoLogon) {
        this.autoLogon = autoLogon;
    }

    public String getDomainName() {
        return domainName;
    }

    @DataBoundSetter
    public void setDomainName(String domainName) {
        this.domainName = Util.fixEmptyAndTrim(domainName);
    }

    public String getDomainOUPath() {
        return domainOUPath;
    }

    @DataBoundSetter
    public void setDomainOUPath(String domainOUPath) {
        this.domainOUPath = Util.fixEmptyAndTrim(domainOUPath);
    }

    public String getDomainJoinCredentialsId() {
        return domainJoinCredentialsId;
    }

    @DataBoundSetter
    public void setDomainJoinCredentialsId(String domainJoinCredentialsId) {
        this.domainJoinCredentialsId = Util.fixEmpty(domainJoinCredentialsId);
    }

    public String getAgentServiceCredentialsId() {
        return agentServiceCredentialsId;
    }

    @DataBoundSetter
    public void setAgentServiceCredentialsId(String agentServiceCredentialsId) {
        this.agentServiceCredentialsId = Util.fixEmpty(agentServiceCredentialsId);
    }

    @Override
    @DataBoundSetter
    public void setLicenseType(String licenseType) {
        super.setLicenseType(licenseType);
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) {
            return true;
        }
        if (o == null || getClass() != o.getClass()) {
            return false;
        }
        WindowsOSConfiguration that = (WindowsOSConfiguration) o;
        return preInstallSsh == that.preInstallSsh
                && disableWindowsUpdates == that.disableWindowsUpdates
                && Objects.equals(autoLogon == null ? null : autoLogon.getScript(),
                        that.autoLogon == null ? null : that.autoLogon.getScript())
                && (autoLogon == null) == (that.autoLogon == null)
                && Objects.equals(domainName, that.domainName)
                && Objects.equals(domainOUPath, that.domainOUPath)
                && Objects.equals(domainJoinCredentialsId, that.domainJoinCredentialsId)
                && Objects.equals(agentServiceCredentialsId, that.agentServiceCredentialsId)
                && Objects.equals(getLicenseType(), that.getLicenseType());
    }

    @Override
    public int hashCode() {
        return Objects.hash(preInstallSsh, disableWindowsUpdates, domainName, domainOUPath,
                domainJoinCredentialsId, agentServiceCredentialsId, getLicenseType());
    }

    @Extension(ordinal = 1)
    @Symbol("windows")
    public static class DescriptorImpl extends AzureOSConfigurationDescriptor {

        @NonNull
        @Override
        public String getDisplayName() {
            return Constants.OS_TYPE_WINDOWS;
        }

        @Override
        protected List<String> getLicenseTypes() {
            return List.of(Constants.LICENSE_TYPE_NONE,
                    Constants.LICENSE_TYPE_WINDOWS_CLIENT, Constants.LICENSE_TYPE_WINDOWS_SERVER);
        }

        @POST
        public ListBoxModel doFillDomainJoinCredentialsIdItems(@QueryParameter String domainJoinCredentialsId) {
            return usernamePasswordCredentials(domainJoinCredentialsId);
        }

        @POST
        public ListBoxModel doFillAgentServiceCredentialsIdItems(@QueryParameter String agentServiceCredentialsId) {
            return usernamePasswordCredentials(agentServiceCredentialsId);
        }

        @POST
        public FormValidation doCheckDomainName(
                @QueryParameter String value, @QueryParameter String domainJoinCredentialsId) {
            if (Util.fixEmptyAndTrim(value) == null && Util.fixEmpty(domainJoinCredentialsId) != null) {
                return FormValidation.warning(Messages.WindowsOSConfiguration_CredentialsNeedDomain());
            }
            return FormValidation.ok();
        }

        @POST
        public FormValidation doCheckDomainJoinCredentialsId(
                @QueryParameter String value, @QueryParameter String domainName) {
            if (Util.fixEmpty(value) == null && Util.fixEmptyAndTrim(domainName) != null) {
                return FormValidation.error(Messages.WindowsOSConfiguration_DomainNeedsCredentials());
            }
            return FormValidation.ok();
        }

        @POST
        public FormValidation doCheckAgentServiceCredentialsId(
                @QueryParameter String value, @RelativePath("..") @QueryParameter String initScript) {
            if (Util.fixEmpty(value) != null && Util.fixEmptyAndTrim(initScript) == null) {
                return FormValidation.warning(Messages.WindowsOSConfiguration_AgentServiceNeedsInboundScript());
            }
            return FormValidation.ok();
        }

        private static ListBoxModel usernamePasswordCredentials(String currentValue) {
            StandardListBoxModel model = new StandardListBoxModel();
            Jenkins context = Jenkins.get();
            if (!context.hasPermission(Jenkins.ADMINISTER)) {
                return model.includeCurrentValue(currentValue);
            }

            return model
                    .includeEmptyValue()
                    .includeAs(ACL.SYSTEM, context, StandardUsernamePasswordCredentials.class);
        }
    }
}
