package com.microsoft.azure.vmagent.scaleset;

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

    private final String resourceGroup;

    private final String scaleSetName;

    private final String instanceId;

    public ScaleSetInstance(@NonNull String resourceGroup, @NonNull String scaleSetName, @NonNull String instanceId) {
        this.resourceGroup = resourceGroup;
        this.scaleSetName = scaleSetName;
        this.instanceId = instanceId;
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
     * @return the name of the agent on the instance, which is also the name Azure gives the instance: the name of
     *     the scale set, an underscore and the instance ID
     */
    public String getAgentName() {
        return scaleSetName + "_" + instanceId;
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
                && instanceId.equals(other.instanceId);
    }

    @Override
    public int hashCode() {
        return Objects.hash(scaleSetKey(), instanceId);
    }

    @Override
    public String toString() {
        return resourceGroup + "/" + getAgentName();
    }
}
