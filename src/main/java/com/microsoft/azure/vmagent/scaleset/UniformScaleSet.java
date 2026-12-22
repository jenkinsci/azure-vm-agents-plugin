package com.microsoft.azure.vmagent.scaleset;

import com.microsoft.azure.vmagent.Messages;
import edu.umd.cs.findbugs.annotations.CheckForNull;
import edu.umd.cs.findbugs.annotations.NonNull;
import hudson.Extension;
import hudson.Util;
import hudson.model.AbstractDescribableImpl;
import hudson.model.Descriptor;
import hudson.util.FormValidation;
import java.io.Serial;
import java.io.Serializable;
import java.util.Locale;
import java.util.Objects;
import org.kohsuke.stapler.DataBoundConstructor;
import org.kohsuke.stapler.DataBoundSetter;
import org.kohsuke.stapler.QueryParameter;
import org.kohsuke.stapler.verb.POST;

/**
 * An existing virtual machine scale set in Uniform orchestration mode that a template's agents come from.
 *
 * <p>The scale set is created in Azure, with its image, size, network and extensions; the plugin only adds
 * instances to it for new agents and deletes the instance of an agent when the agent is deleted.
 */
public class UniformScaleSet extends AbstractDescribableImpl<UniformScaleSet> implements Serializable {

    @Serial
    private static final long serialVersionUID = 1L;

    private final String name;

    /** The resource group of the scale set, null for the resource group of the cloud. */
    private String resourceGroup;

    /** Whether SSH agents on Linux run the init script with sudo; null for the default, true. */
    private Boolean executeInitScriptAsRoot;

    @DataBoundConstructor
    public UniformScaleSet(String name) {
        this.name = Util.fixEmptyAndTrim(name);
    }

    @CheckForNull
    public String getName() {
        return name;
    }

    @CheckForNull
    public String getResourceGroup() {
        return resourceGroup;
    }

    @DataBoundSetter
    public void setResourceGroup(String resourceGroup) {
        this.resourceGroup = Util.fixEmptyAndTrim(resourceGroup);
    }

    /**
     * @return whether SSH agents on Linux run the init script as root. Inbound agents run it with Run Command, as root.
     */
    public boolean isExecuteInitScriptAsRoot() {
        return !Boolean.FALSE.equals(executeInitScriptAsRoot);
    }

    @DataBoundSetter
    public void setExecuteInitScriptAsRoot(boolean executeInitScriptAsRoot) {
        this.executeInitScriptAsRoot = executeInitScriptAsRoot;
    }

    /**
     * @param cloudResourceGroup the resource group of the cloud
     * @return the resource group the scale set is in
     */
    @NonNull
    public String resolveResourceGroup(String cloudResourceGroup) {
        return resourceGroup == null ? Util.fixNull(cloudResourceGroup) : resourceGroup;
    }

    /**
     * @return a key that is the same for every reference to the same scale set, whatever the case of its names
     */
    static String key(String resourceGroup, String name) {
        return (resourceGroup + "/" + name).toLowerCase(Locale.ROOT);
    }

    @Override
    public boolean equals(Object o) {
        // the settings, so that a pool's agents are replaced when they change
        return o instanceof UniformScaleSet other && Objects.equals(name, other.name)
                && Objects.equals(resourceGroup, other.resourceGroup)
                && isExecuteInitScriptAsRoot() == other.isExecuteInitScriptAsRoot();
    }

    @Override
    public int hashCode() {
        return Objects.hash(name, resourceGroup, isExecuteInitScriptAsRoot());
    }

    @Override
    public String toString() {
        return "UniformScaleSet{name='" + name + "', resourceGroup='" + resourceGroup + "'}";
    }

    @Extension
    public static class DescriptorImpl extends Descriptor<UniformScaleSet> {

        @NonNull
        @Override
        public String getDisplayName() {
            return Messages.UniformScaleSet_DisplayName();
        }

        @POST
        @SuppressWarnings("lgtm[jenkins/no-permission-check]") // only checks the value given
        public FormValidation doCheckName(@QueryParameter String value) {
            return Util.fixEmptyAndTrim(value) == null
                    ? FormValidation.error(Messages.UniformScaleSet_Name_Required()) : FormValidation.ok();
        }
    }
}
