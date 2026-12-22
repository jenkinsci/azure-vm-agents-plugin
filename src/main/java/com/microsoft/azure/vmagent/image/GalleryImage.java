package com.microsoft.azure.vmagent.image;

import com.microsoft.azure.vmagent.AzureVMAgentTemplate.ImageReferenceTypeClass;
import com.microsoft.azure.vmagent.Messages;
import com.microsoft.azure.vmagent.util.Constants;
import hudson.Extension;
import hudson.Util;
import java.util.Objects;
import org.jenkinsci.Symbol;
import org.kohsuke.stapler.DataBoundConstructor;
import org.kohsuke.stapler.DataBoundSetter;

/**
 * An image definition in an Azure Compute Gallery.
 */
public class GalleryImage extends AzureImage {

    private static final long serialVersionUID = 1L;

    private final String resourceGroup;

    private final String galleryName;

    private final String definition;

    private String version = Constants.VERSION_LATEST;

    private String subscriptionId;

    private boolean specialized;

    @DataBoundConstructor
    public GalleryImage(String resourceGroup, String galleryName, String definition) {
        this.resourceGroup = Util.fixEmptyAndTrim(resourceGroup);
        this.galleryName = Util.fixEmptyAndTrim(galleryName);
        this.definition = Util.fixEmptyAndTrim(definition);
    }

    public String getResourceGroup() {
        return resourceGroup;
    }

    public String getGalleryName() {
        return galleryName;
    }

    public String getDefinition() {
        return definition;
    }

    public String getVersion() {
        return version;
    }

    @DataBoundSetter
    public void setVersion(String version) {
        this.version = Util.fixEmptyAndTrim(version) == null ? Constants.VERSION_LATEST : version.trim();
    }

    /**
     * @return the subscription of the gallery, if not the cloud's
     */
    public String getSubscriptionId() {
        return subscriptionId;
    }

    @DataBoundSetter
    public void setSubscriptionId(String subscriptionId) {
        this.subscriptionId = Util.fixEmptyAndTrim(subscriptionId);
    }

    public boolean isSpecialized() {
        return specialized;
    }

    @DataBoundSetter
    public void setSpecialized(boolean specialized) {
        this.specialized = specialized;
    }

    @Override
    public ImageReferenceTypeClass toImageReference() {
        ImageReferenceTypeClass reference = new ImageReferenceTypeClass(
                null, null, null, null, null, null, galleryName, definition, version, subscriptionId, resourceGroup);
        reference.setGalleryImageSpecialized(specialized);
        return reference;
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) {
            return true;
        }
        if (!(o instanceof GalleryImage that)) {
            return false;
        }
        return specialized == that.specialized && Objects.equals(resourceGroup, that.resourceGroup)
                && Objects.equals(galleryName, that.galleryName) && Objects.equals(definition, that.definition)
                && Objects.equals(version, that.version) && Objects.equals(subscriptionId, that.subscriptionId);
    }

    @Override
    public int hashCode() {
        return Objects.hash(resourceGroup, galleryName, definition, version, subscriptionId, specialized);
    }

    @Extension(ordinal = GALLERY)
    @Symbol("gallery")
    public static class DescriptorImpl extends AzureImageDescriptor {

        @Override
        public String getDisplayName() {
            return Messages.GalleryImage_displayName();
        }
    }
}
