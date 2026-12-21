package com.microsoft.azure.vmagent.os;

import com.microsoft.azure.vmagent.util.Constants;
import edu.umd.cs.findbugs.annotations.NonNull;
import hudson.Extension;
import java.util.List;
import java.util.Objects;
import org.jenkinsci.Symbol;
import org.kohsuke.stapler.DataBoundConstructor;
import org.kohsuke.stapler.DataBoundSetter;

/**
 * Settings that only apply to Linux agents.
 */
public class LinuxOSConfiguration extends AzureOSConfiguration {

    private static final long serialVersionUID = 1L;

    private boolean executeInitScriptAsRoot = true;

    @DataBoundConstructor
    public LinuxOSConfiguration() {
    }

    @Override
    public String getOsType() {
        return Constants.OS_TYPE_LINUX;
    }

    public boolean isExecuteInitScriptAsRoot() {
        return executeInitScriptAsRoot;
    }

    @DataBoundSetter
    public void setExecuteInitScriptAsRoot(boolean executeInitScriptAsRoot) {
        this.executeInitScriptAsRoot = executeInitScriptAsRoot;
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
        LinuxOSConfiguration that = (LinuxOSConfiguration) o;
        return executeInitScriptAsRoot == that.executeInitScriptAsRoot
                && Objects.equals(getLicenseType(), that.getLicenseType());
    }

    @Override
    public int hashCode() {
        return Objects.hash(executeInitScriptAsRoot, getLicenseType());
    }

    @Extension(ordinal = 2)
    @Symbol("linux")
    public static class DescriptorImpl extends AzureOSConfigurationDescriptor {

        @NonNull
        @Override
        public String getDisplayName() {
            return Constants.OS_TYPE_LINUX;
        }

        @Override
        protected List<String> getLicenseTypes() {
            return List.of(Constants.LICENSE_TYPE_NONE,
                    "RHEL_BASE", "RHEL_BYOS", "RHEL_EUS", "RHEL_SAPAPPS", "RHEL_SAPHA", "RHEL_BASESAPAPPS",
                    "RHEL_BASESAPHA", "SLES", "SLES_BYOS", "SLES_SAP", "SLES_HPC");
        }
    }
}
