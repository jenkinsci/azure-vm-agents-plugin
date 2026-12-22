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
 * An image from the Azure Marketplace.
 */
public class MarketplaceImage extends AzureImage {

    private static final long serialVersionUID = 1L;

    private final String publisher;

    private final String offer;

    private final String sku;

    private String version = Constants.VERSION_LATEST;

    @DataBoundConstructor
    public MarketplaceImage(String publisher, String offer, String sku) {
        this.publisher = Util.fixEmptyAndTrim(publisher);
        this.offer = Util.fixEmptyAndTrim(offer);
        this.sku = Util.fixEmptyAndTrim(sku);
    }

    public String getPublisher() {
        return publisher;
    }

    public String getOffer() {
        return offer;
    }

    public String getSku() {
        return sku;
    }

    public String getVersion() {
        return version;
    }

    @DataBoundSetter
    public void setVersion(String version) {
        this.version = Util.fixEmptyAndTrim(version) == null ? Constants.VERSION_LATEST : version.trim();
    }

    @Override
    public ImageReferenceTypeClass toImageReference() {
        return reference(null, null, publisher, offer, sku, version);
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) {
            return true;
        }
        if (!(o instanceof MarketplaceImage that)) {
            return false;
        }
        return Objects.equals(publisher, that.publisher) && Objects.equals(offer, that.offer)
                && Objects.equals(sku, that.sku) && Objects.equals(version, that.version);
    }

    @Override
    public int hashCode() {
        return Objects.hash(publisher, offer, sku, version);
    }

    @Extension(ordinal = MARKETPLACE)
    @Symbol("marketplace")
    public static class DescriptorImpl extends AzureImageDescriptor {

        @Override
        public String getDisplayName() {
            return Messages.MarketplaceImage_displayName();
        }
    }
}
