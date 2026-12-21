package com.microsoft.azure.vmagent.image;

import com.microsoft.azure.vmagent.AzureVMAgentTemplate.ImageReferenceTypeClass;
import com.microsoft.azure.vmagent.Messages;
import hudson.Extension;
import hudson.Util;
import java.util.Objects;
import org.jenkinsci.Symbol;
import org.kohsuke.stapler.DataBoundConstructor;

/**
 * A managed image, by its resource ID.
 */
public class ManagedImage extends AzureImage {

    private static final long serialVersionUID = 1L;

    private final String id;

    @DataBoundConstructor
    public ManagedImage(String id) {
        this.id = Util.fixEmptyAndTrim(id);
    }

    public String getId() {
        return id;
    }

    @Override
    public ImageReferenceTypeClass toImageReference() {
        return reference(null, id, null, null, null, null);
    }

    @Override
    public boolean equals(Object o) {
        return this == o || o instanceof ManagedImage that && Objects.equals(id, that.id);
    }

    @Override
    public int hashCode() {
        return Objects.hashCode(id);
    }

    @Extension(ordinal = 2)
    @Symbol("managed")
    public static class DescriptorImpl extends AzureImageDescriptor {

        @Override
        public String getDisplayName() {
            return Messages.ManagedImage_displayName();
        }
    }
}
