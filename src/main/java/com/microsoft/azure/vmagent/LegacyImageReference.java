package com.microsoft.azure.vmagent;

import com.microsoft.azure.vmagent.image.AzureImage;
import com.microsoft.azure.vmagent.image.GalleryImage;
import com.microsoft.azure.vmagent.image.ManagedImage;
import com.microsoft.azure.vmagent.image.MarketplaceImage;
import com.microsoft.azure.vmagent.image.VhdImage;
import hudson.Util;
import java.io.Serial;
import java.io.Serializable;
import java.util.stream.Stream;

/**
 * A custom image as templates saved it before they kept an {@link AzureImage}: read from their configuration, and
 * converted with {@link #toImage()}.
 */
final class LegacyImageReference implements Serializable {

    @Serial
    private static final long serialVersionUID = 1L;

    private String uri;
    private String id;
    private String publisher;
    private String offer;
    private String sku;
    private String version;
    private String galleryName;
    private String galleryImageDefinition;
    private String galleryImageVersion;
    private boolean galleryImageSpecialized;
    private String gallerySubscriptionId;
    private String galleryResourceGroup;
    /** The kind of image, such as {@code GALLERY}; null in older configuration, where the settings tell. */
    private String type;

    private LegacyImageReference() {
    }

    /**
     * @return whether a custom image is set, which made the template use it rather than a built-in image
     */
    boolean isSet() {
        return Stream.of(uri, id, publisher, offer, sku).anyMatch(value -> Util.fixEmptyAndTrim(value) != null);
    }

    AzureImage toImage() {
        switch (type == null ? typeOfSettings() : type) {
            case "CUSTOM":
                return new VhdImage(uri);
            case "CUSTOM_IMAGE":
                return new ManagedImage(id);
            case "GALLERY":
                GalleryImage gallery = new GalleryImage(galleryResourceGroup, galleryName, galleryImageDefinition);
                gallery.setVersion(galleryImageVersion);
                gallery.setSubscriptionId(gallerySubscriptionId);
                gallery.setSpecialized(galleryImageSpecialized);
                return gallery;
            default:
                MarketplaceImage marketplace = new MarketplaceImage(publisher, offer, sku);
                marketplace.setVersion(version);
                return marketplace;
        }
    }

    private String typeOfSettings() {
        if (Util.fixEmpty(uri) != null) {
            return "CUSTOM";
        }
        if (Util.fixEmpty(id) != null) {
            return "CUSTOM_IMAGE";
        }
        return Util.fixEmpty(galleryName) != null ? "GALLERY" : "REFERENCE";
    }
}
