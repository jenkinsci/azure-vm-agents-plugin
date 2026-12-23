package com.microsoft.azure.vmagent.scaleset;

import edu.umd.cs.findbugs.annotations.CheckForNull;
import edu.umd.cs.findbugs.annotations.NonNull;
import java.io.Serial;
import java.io.Serializable;
import java.util.Objects;

/**
 * An instance of a Uniform scale set, which an agent runs on.
 */
public final class ScaleSetInstance implements Serializable {

    @Serial
    private static final long serialVersionUID = 1L;

    /** How much of the ID of the instance's VM is in the name of its agent. */
    private static final int VM_ID_LENGTH = 8;

    private final String resourceGroup;

    private final String scaleSetName;

    private final String instanceId;

    /** The subscription of the scale set, as the same resource group and name can be in more than one. */
    @CheckForNull
    private final String subscriptionId;

    /**
     * The unique ID Azure gave the scale set, so that an instance of a scale set deleted and created again under the
     * same name, whose instance IDs start again, is not taken for one the plugin added.
     */
    @CheckForNull
    private final String scaleSetId;

    /**
     * The unique ID Azure gave the instance's VM, so that an instance added after this one was deleted, which Azure
     * can give the same instance ID, is not taken for it.
     */
    @CheckForNull
    private final String vmId;

    public ScaleSetInstance(@NonNull String resourceGroup, @NonNull String scaleSetName, @NonNull String instanceId) {
        this(null, null, resourceGroup, scaleSetName, instanceId);
    }

    public ScaleSetInstance(@CheckForNull String subscriptionId, @CheckForNull String scaleSetId,
                            @NonNull String resourceGroup, @NonNull String scaleSetName, @NonNull String instanceId) {
        this(subscriptionId, scaleSetId, resourceGroup, scaleSetName, instanceId, null);
    }

    public ScaleSetInstance(@CheckForNull String subscriptionId, @CheckForNull String scaleSetId,
                            @NonNull String resourceGroup, @NonNull String scaleSetName, @NonNull String instanceId,
                            @CheckForNull String vmId) {
        this.subscriptionId = subscriptionId;
        this.scaleSetId = scaleSetId;
        this.vmId = vmId;
        this.resourceGroup = resourceGroup;
        this.scaleSetName = scaleSetName;
        this.instanceId = instanceId;
    }

    @CheckForNull
    public String getSubscriptionId() {
        return subscriptionId;
    }

    @CheckForNull
    public String getScaleSetId() {
        return scaleSetId;
    }

    @CheckForNull
    public String getVmId() {
        return vmId;
    }

    public String getResourceGroup() {
        return resourceGroup;
    }

    public String getScaleSetName() {
        return scaleSetName;
    }

    public String getInstanceId() {
        return instanceId;
    }

    /**
     * @return the name Azure gives the instance: the name of the scale set, an underscore and the instance ID
     */
    public String getInstanceName() {
        return scaleSetName + "_" + instanceId;
    }

    /**
     * @return the name of the agent on the instance: the instance's name, and the start of the ID of its VM, so that
     *     an agent of a VM given the instance ID of a deleted one has a name, and an inbound secret, of its own
     */
    public String getAgentName() {
        return vmId == null ? getInstanceName()
                : getInstanceName() + "-" + vmId.substring(0, Math.min(VM_ID_LENGTH, vmId.length()));
    }

    /**
     * @return whether the instance is in the scale set, whatever the case of the names
     */
    public boolean isIn(String otherResourceGroup, String otherScaleSetName) {
        return scaleSetKey().equals(UniformScaleSet.key(otherResourceGroup, otherScaleSetName));
    }

    String scaleSetKey() {
        return UniformScaleSet.key(resourceGroup, scaleSetName);
    }

    @Override
    public boolean equals(Object o) {
        return o instanceof ScaleSetInstance other && scaleSetKey().equals(other.scaleSetKey())
                && instanceId.equals(other.instanceId) && Objects.equals(subscriptionId, other.subscriptionId)
                && Objects.equals(scaleSetId, other.scaleSetId) && Objects.equals(vmId, other.vmId);
    }

    @Override
    public int hashCode() {
        return Objects.hash(scaleSetKey(), instanceId, subscriptionId, scaleSetId, vmId);
    }

    @Override
    public String toString() {
        return resourceGroup + "/" + getInstanceName();
    }
}
