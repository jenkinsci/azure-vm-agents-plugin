package com.microsoft.azure.vmagent.image;

import com.microsoft.azure.vmagent.AzureVMAgentTemplate.ImageReferenceTypeClass;
import com.microsoft.azure.vmagent.Messages;
import hudson.Extension;
import hudson.Util;
import java.util.Objects;
import org.jenkinsci.Symbol;
import org.kohsuke.stapler.DataBoundConstructor;

/**
 * A VHD in a storage account, used with unmanaged disks.
 */
public class VhdImage extends AzureImage {

    private static final long serialVersionUID = 1L;

    private final String uri;

    @DataBoundConstructor
    public VhdImage(String uri) {
        this.uri = Util.fixEmptyAndTrim(uri);
    }

    public String getUri() {
        return uri;
    }

    @Override
    public ImageReferenceTypeClass toImageReference() {
        return reference(uri, null, null, null, null, null);
    }

    @Override
    public boolean equals(Object o) {
        return this == o || o instanceof VhdImage that && Objects.equals(uri, that.uri);
    }

    @Override
    public int hashCode() {
        return Objects.hashCode(uri);
    }

    @Extension(ordinal = 1)
    @Symbol("vhd")
    public static class DescriptorImpl extends AzureImageDescriptor {

        @Override
        public String getDisplayName() {
            return Messages.VhdImage_displayName();
        }
    }
}
