package com.microsoft.azure.vmagent;

import com.microsoft.azure.vmagent.util.CleanUpAction;
import hudson.Extension;
import hudson.model.Computer;
import hudson.slaves.ComputerListener;
import hudson.slaves.OfflineCause;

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
        if (!(c instanceof AzureVMComputer computer)) {
            return;
        }
        AzureVMAgent agent = computer.getNode();
        // an agent taken offline by a user or by the plugin is not evicted
        if (agent == null || !agent.getTemplate().isSpotInstance() || agent.isCleanUpBlocked()
                || cause instanceof OfflineCause.UserCause || cause instanceof OfflineCause.SimpleOfflineCause) {
            return;
        }
        Computer.threadPoolForRemoting.submit(() -> handleOffline(agent));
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
            agent.blockCleanUpAction();
            agent.deprovision(Messages._Spot_Evicted());
        } catch (Exception e) {
            LOGGER.log(Level.WARNING, "Could not remove evicted agent " + agent.getNodeName(), e);
            agent.setCleanUpAction(CleanUpAction.DELETE, Messages._Spot_Evicted());
        }
    }

    /**
     * With the eviction policy the plugin uses, Azure deletes an evicted VM.
     */
    boolean isEvicted(AzureVMAgent agent) throws Exception {
        return !AzureVMManagementServiceDelegate.virtualMachineExists(agent);
    }
}
