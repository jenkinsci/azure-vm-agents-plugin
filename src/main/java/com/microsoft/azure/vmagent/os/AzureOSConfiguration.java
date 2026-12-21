package com.microsoft.azure.vmagent.os;

import com.microsoft.azure.vmagent.util.Constants;
import hudson.ExtensionPoint;
import hudson.Util;
import hudson.model.AbstractDescribableImpl;
import hudson.model.Descriptor;
import hudson.util.ListBoxModel;
import java.io.Serializable;
import java.util.List;
import jenkins.model.Jenkins;
import org.kohsuke.stapler.verb.POST;

/**
 * Operating system specific settings of an agent template.
 *
 * <p>Only the settings that apply to the selected operating system are offered, so that Linux templates are not
 * cluttered with Windows options and vice versa.
 */
public abstract class AzureOSConfiguration extends AbstractDescribableImpl<AzureOSConfiguration>
        implements ExtensionPoint, Serializable {

    private static final long serialVersionUID = 1L;

    private String licenseType;

    /**
     * @return the Azure operating system type, one of {@link com.microsoft.azure.vmagent.util.Constants#OS_TYPE_LINUX}
     * or {@link com.microsoft.azure.vmagent.util.Constants#OS_TYPE_WINDOWS}
     */
    public abstract String getOsType();

    /**
     * @return the license type, or null when no license applies; "None" from the form is the same as null
     */
    public String getLicenseType() {
        return Constants.LICENSE_TYPE_NONE.equals(licenseType) || Util.fixEmpty(licenseType) == null
                ? null : licenseType;
    }

    public void setLicenseType(String licenseType) {
        this.licenseType = licenseType;
    }

    public abstract static class AzureOSConfigurationDescriptor extends Descriptor<AzureOSConfiguration> {

        /**
         * @return the license types that can be used with this operating system.
         */
        protected abstract List<String> getLicenseTypes();

        @POST
        public ListBoxModel doFillLicenseTypeItems() {
            // the license types are not secret, everyone who can see the template can see them
            Jenkins.get().checkPermission(Jenkins.SYSTEM_READ);
            ListBoxModel model = new ListBoxModel();
            for (String licenseType : getLicenseTypes()) {
                model.add(licenseType);
            }
            return model;
        }
    }
}
