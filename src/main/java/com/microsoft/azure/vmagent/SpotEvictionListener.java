package com.microsoft.azure.vmagent;

import com.microsoft.azure.vmagent.exceptions.AzureCloudException;
import com.microsoft.azure.vmagent.util.CleanUpAction;
import hudson.Extension;
import hudson.model.Computer;
import hudson.slaves.ComputerListener;
import hudson.slaves.OfflineCause;
import jenkins.model.Jenkins;

import java.io.IOException;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * Removes agents on spot virtual machines that Azure evicted, which are deleted with them, as soon as they go
 * offline, instead of at the next run of the cleanup task. Pipeline builds that retry with
 * {@code retry(conditions: [agent()], count: 2)} then retry straight away, as that applies when the agent is removed.
 */
@Extension
public class SpotEvictionListener extends ComputerListener {

    private static final Logger LOGGER = Logger.getLogger(SpotEvictionListener.class.getName());

    @Override
    public void onOffline(Computer c, OfflineCause cause) {
        if (c instanceof AzureVMComputer computer && mayBeEvicted(computer, cause)) {
            AzureVMAgent agent = computer.getNode();
            Computer.threadPoolForRemoting.submit(() -> handleOffline(agent));
        }
    }

    /**
     * @return whether the agent is on a spot virtual machine and went offline for a reason other than the user or
     *     the plugin taking it offline
     */
    static boolean mayBeEvicted(AzureVMComputer computer, OfflineCause cause) {
        AzureVMAgent agent = computer.getNode();
        // the spot setting of a template is not used with a scale set, whose instances the clean up checks
        if (agent == null || agent.getTemplate() == null || !agent.getTemplate().isSpotInstance()
                || agent.getScaleSetInstance() != null || agent.isCleanUpBlocked()) {
            return false;
        }
        // The cause is why the channel closed, so an agent a user had already taken offline is checked as well:
        // the cleanup task keeps those for investigation
        return !(cause instanceof OfflineCause.UserCause || cause instanceof OfflineCause.SimpleOfflineCause
                || computer.isSetOfflineByUser());
    }

    void handleOffline(AzureVMAgent agent) {
        try {
            if (!isEvicted(agent)) {
                return;
            }
        } catch (Exception e) {
            LOGGER.log(Level.WARNING, "Could not check whether spot VM " + agent.getNodeName() + " was evicted", e);
            return;
        }
        LOGGER.log(Level.INFO, "Spot VM {0} was evicted, removing the agent", agent.getNodeName());
        try {
            // retired first, so that a restart before it is removed doesn't keep the agent
            agent.retire(Messages._Spot_Evicted());
            agent.blockCleanUpAction();
            remove(agent);
        } catch (Exception e) {
            LOGGER.log(Level.WARNING, "Could not remove evicted agent " + agent.getNodeName(), e);
            agent.setCleanUpAction(CleanUpAction.DELETE, Messages._Spot_Evicted());
        }
    }

    /**
     * With the eviction policy the plugin uses, Azure deletes an evicted VM. Only an answer from Azure that it
     * doesn't exist counts: an error, or an agent without a cloud, is not an eviction.
     */
    boolean isEvicted(AzureVMAgent agent) throws AzureCloudException {
        AzureVMManagementServiceDelegate delegate = agent.getServiceDelegate();
        if (delegate == null) {
            throw AzureCloudException.create("The cloud of agent " + agent.getNodeName() + " was not found");
        }
        return !delegate.virtualMachineExists(agent.getNodeName(), agent.getResourceGroupName());
    }

    /**
     * Removes the agent of a VM that no longer exists, without the teardown of {@link AzureVMAgent#deprovision},
     * which could spend minutes trying to run the terminate script over SSH.
     */
    void remove(AzureVMAgent agent) throws IOException {
        AzureVMCloud cloud = agent.getCloud();
        if (cloud != null) {
            cloud.adjustApproximateVirtualMachineCount(-1, agent.getTemplate());
        }
        Jenkins.get().removeNode(agent);
    }
}
