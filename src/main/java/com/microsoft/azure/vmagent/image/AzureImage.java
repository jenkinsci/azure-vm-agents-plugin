package com.microsoft.azure.vmagent.image;

import com.microsoft.azure.vmagent.AzureVMAgentTemplate.ImageReferenceTypeClass;
import hudson.model.AbstractDescribableImpl;
import hudson.model.Descriptor;
import java.io.Serializable;

/**
 * The image an agent template creates its virtual machines from.
 *
 * <p>Used by the form and Configuration as Code. The template stores the image in its own fields, see
 * {@link #toImageReference()} and {@link #fromImageReference(ImageReferenceTypeClass)}.
 */
public abstract class AzureImage extends AbstractDescribableImpl<AzureImage> implements Serializable {

    private static final long serialVersionUID = 1L;

    // the order of the image types in the form
    static final int BUILT_IN = 5;
    static final int MARKETPLACE = 4;
    static final int GALLERY = 3;

    /**
     * @return the custom image as the template stores it; empty for a built-in image
     */
    public abstract ImageReferenceTypeClass toImageReference();

    /**
     * @param reference a custom image as the template stores it
     * @return the image
     */
    public static AzureImage fromImageReference(ImageReferenceTypeClass reference) {
        if (reference == null) {
            return new MarketplaceImage(null, null, null);
        }
        switch (reference.getType()) {
            case CUSTOM:
                return new VhdImage(reference.getUri());
            case CUSTOM_IMAGE:
                return new ManagedImage(reference.getId());
            case GALLERY:
                GalleryImage gallery = new GalleryImage(reference.getGalleryResourceGroup(),
                        reference.getGalleryName(), reference.getGalleryImageDefinition());
                gallery.setVersion(reference.getGalleryImageVersion());
                gallery.setSubscriptionId(reference.getGallerySubscriptionId());
                gallery.setSpecialized(reference.getGalleryImageSpecialized());
                return gallery;
            default:
                MarketplaceImage marketplace = new MarketplaceImage(
                        reference.getPublisher(), reference.getOffer(), reference.getSku());
                marketplace.setVersion(reference.getVersion());
                return marketplace;
        }
    }

    static ImageReferenceTypeClass reference(String uri, String id, String publisher, String offer, String sku,
                                             String version) {
        return new ImageReferenceTypeClass(uri, id, publisher, offer, sku, version, null, null, null, null, null);
    }

    public abstract static class AzureImageDescriptor extends Descriptor<AzureImage> {
    }
}
