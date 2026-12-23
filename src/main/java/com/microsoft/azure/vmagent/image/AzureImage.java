package com.microsoft.azure.vmagent.image;

import hudson.model.AbstractDescribableImpl;
import hudson.model.Descriptor;
import jenkins.model.Jenkins;
import java.io.Serializable;

/**
 * The image an agent template creates its virtual machines from.
 *
 * <p>Each kind of image is a subclass, with the settings of that kind.
 */
public abstract class AzureImage extends AbstractDescribableImpl<AzureImage> implements Serializable {

    private static final long serialVersionUID = 1L;

    // the order of the image types in the form
    static final int BUILT_IN = 5;
    static final int MARKETPLACE = 4;
    static final int GALLERY = 3;

    /**
     * @return a copy of the image, so that changing one does not change the other
     */
    public AzureImage copy() {
        return (AzureImage) Jenkins.XSTREAM2.fromXML(Jenkins.XSTREAM2.toXML(this));
    }

    public abstract static class AzureImageDescriptor extends Descriptor<AzureImage> {
    }
}
