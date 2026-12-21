package com.microsoft.azure.vmagent.image;

import com.microsoft.azure.vmagent.AzureVMAgentTemplate.ImageReferenceTypeClass;
import com.microsoft.azure.vmagent.Messages;
import com.microsoft.azure.vmagent.util.Constants;
import hudson.Extension;
import hudson.Util;
import hudson.util.ListBoxModel;
import java.util.List;
import java.util.Objects;
import org.jenkinsci.Symbol;
import org.kohsuke.stapler.DataBoundConstructor;
import org.kohsuke.stapler.DataBoundSetter;

/**
 * A Windows Server or Ubuntu image with Java, and optionally other tools, installed by the plugin.
 */
public class BuiltInImage extends AzureImage {

    private static final long serialVersionUID = 1L;

    /** The images offered, the first is the default. */
    public static final List<String> NAMES = List.of(Constants.UBUNTU_2604_LTS, Constants.UBUNTU_2404_LTS,
            Constants.UBUNTU_2204_LTS, Constants.WINDOWS_SERVER_2025, Constants.WINDOWS_SERVER_2022,
            Constants.WINDOWS_SERVER_2019);

    private final String name;

    private boolean installGit;

    private boolean installMaven;

    private boolean installDocker;

    private boolean installQemu;

    @DataBoundConstructor
    public BuiltInImage(String name) {
        String image = Util.fixEmpty(name) == null ? NAMES.get(0) : name;
        // Ubuntu 20.04 is no longer offered
        this.name = Constants.UBUNTU_2004_LTS.equals(image) ? Constants.UBUNTU_2204_LTS : image;
    }

    public String getName() {
        return name;
    }

    public boolean isInstallGit() {
        return installGit;
    }

    @DataBoundSetter
    public void setInstallGit(boolean installGit) {
        this.installGit = installGit;
    }

    public boolean isInstallMaven() {
        return installMaven;
    }

    @DataBoundSetter
    public void setInstallMaven(boolean installMaven) {
        this.installMaven = installMaven;
    }

    public boolean isInstallDocker() {
        return installDocker;
    }

    @DataBoundSetter
    public void setInstallDocker(boolean installDocker) {
        this.installDocker = installDocker;
    }

    public boolean isInstallQemu() {
        return installQemu;
    }

    @DataBoundSetter
    public void setInstallQemu(boolean installQemu) {
        this.installQemu = installQemu;
    }

    @Override
    public ImageReferenceTypeClass toImageReference() {
        return reference(null, null, null, null, null, null);
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) {
            return true;
        }
        if (!(o instanceof BuiltInImage that)) {
            return false;
        }
        return installGit == that.installGit && installMaven == that.installMaven
                && installDocker == that.installDocker && installQemu == that.installQemu
                && Objects.equals(name, that.name);
    }

    @Override
    public int hashCode() {
        return Objects.hash(name, installGit, installMaven, installDocker, installQemu);
    }

    @Extension(ordinal = BUILT_IN)
    @Symbol("builtIn")
    public static class DescriptorImpl extends AzureImageDescriptor {

        @Override
        public String getDisplayName() {
            return Messages.BuiltInImage_displayName();
        }

        /**
         * Windows Server 2016 is no longer offered, but is kept for the templates that use it.
         *
         * @param image the template's image, if any
         * @return the images to choose from
         */
        /**
         * @param instance the image, or for a new or copied template the submitted form, which is not an image
         */
        public ListBoxModel getNameItems(Object instance) {
            String current = instance instanceof BuiltInImage builtIn ? builtIn.getName() : null;
            ListBoxModel model = new ListBoxModel();
            for (String name : NAMES) {
                model.add(new ListBoxModel.Option(name, name, name.equals(current)));
            }
            if (Constants.WINDOWS_SERVER_2016.equals(current)) {
                model.add(new ListBoxModel.Option(
                        Messages.AzureVMAgentTemplate_builtInImage_unsupported(current), current, true));
            }
            return model;
        }
    }
}
