/*
 Copyright 2016 Microsoft, Inc.

 Licensed under the Apache License, Version 2.0 (the "License");
 you may not use this file except in compliance with the License.
 You may obtain a copy of the License at

 http://www.apache.org/licenses/LICENSE-2.0

 Unless required by applicable law or agreed to in writing, software
 distributed under the License is distributed on an "AS IS" BASIS,
 WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 See the License for the specific language governing permissions and
 limitations under the License.
 */
package com.microsoft.azure.vmagent;

import com.microsoft.azure.vmagent.exceptions.AzureCloudException;
import com.microsoft.azure.vmagent.retry.LinearRetryForAllExceptions;
import com.microsoft.azure.vmagent.retry.NoRetryStrategy;
import com.microsoft.azure.vmagent.retry.RetryStrategy;
import com.microsoft.azure.vmagent.retry.RetryTask;
import com.microsoft.azure.vmagent.util.CleanUpAction;
import com.microsoft.azure.vmagent.util.ExecutionEngine;
import edu.umd.cs.findbugs.annotations.CheckForNull;
import edu.umd.cs.findbugs.annotations.NonNull;
import hudson.Extension;
import hudson.model.Descriptor;
import hudson.model.DescriptorVisibilityFilter;
import hudson.slaves.OfflineCause;
import hudson.slaves.RetentionStrategy;
import java.util.concurrent.Callable;
import org.jenkinsci.Symbol;
import org.kohsuke.stapler.DataBoundConstructor;
import org.kohsuke.stapler.DataBoundSetter;

import java.util.Objects;
import java.util.concurrent.TimeUnit;
import java.util.logging.Level;
import java.util.logging.Logger;

public class AzureVMCloudRetensionStrategy extends AzureVMCloudBaseRetentionStrategy {
    private static final long serialVersionUID = 15743279621L;

    // Configured idle termination
    private final long idleTerminationMillis;

    private final long idleTerminationMinutes;

    private int maxAgeHours;

    private static final Logger LOGGER = Logger.getLogger(AzureVMManagementServiceDelegate.class.getName());

    @DataBoundConstructor
    public AzureVMCloudRetensionStrategy(int idleTerminationMinutes) {
        this.idleTerminationMinutes = idleTerminationMinutes;
        this.idleTerminationMillis = TimeUnit.MINUTES.toMillis(idleTerminationMinutes);
    }

    /**
     * Called by Jenkins to determine what to do with a particular node.
     * Node could be shut down, deleted, etc.
     *
     * @param agentNode Node to check
     * @return Number of minutes before node will be checked again.
     */
    @Override
    public long check(@NonNull AzureVMComputer agentNode) {
        return check(agentNode, new ExecutionEngine());
    }

    protected long check(final AzureVMComputer agentNode, ExecutionEngine executionEngine) {
        // Determine whether we can recycle this machine.
        // The CRS is the way that nodes that are currently operating "correctly"
        // can be retained/reclaimed.  Any failure modes need to be dealt with through
        // the clean up task.

        boolean canRecycle = true;
        // Node must be idle
        canRecycle &= agentNode.isIdle();
        // The node must also be online.  This also implies not temporarily disconnected
        // (like by a user).
        canRecycle &= agentNode.isOnline();
        // The configured idle time must be > 0 (which means leave forever)
        canRecycle &= idleTerminationMillis > 0;
        // The number of ms it's been idle must be greater than the current idle time.
        canRecycle &= idleTerminationMillis < (System.currentTimeMillis() - agentNode.getIdleStartMilliseconds());

        final AzureVMAgent agent = agentNode.getNode();
        if (agent == null) {
            return 1;
        }
        // a new agent is kept while it is provisioned, such as while its init script runs
        if (AzureVMCloud.isProvisioning(agent)) {
            return 1;
        }

        // an agent a user took offline is kept for them, as the cleanup task does
        if (maxAgeHours > 0 && agentNode.isAcceptingTasks() && !agentNode.isSetOfflineByUser()
                && System.currentTimeMillis() - agent.getCreationTime() > TimeUnit.HOURS.toMillis(maxAgeHours)) {
            // replaced by a new agent when needed, so the minimum of a schedule does not keep it
            LOGGER.log(Level.INFO, "Agent {0} is older than {1} hours, deleting it when idle",
                    new Object[]{agentNode.getName(), maxAgeHours});
            agentNode.setAcceptingTasks(false);
            agent.retire(Messages._Max_Age_Reached(maxAgeHours));
            return 1;
        }

        if (canRecycle) {
            canRecycle = keepsScheduledMinimum(agentNode, agent);
        }

        // a retired agent takes no more builds, so once idle it is taken offline for the clean up to delete, also
        // when idle agents are kept, and when it connected again after a restart retired it
        if (!canRecycle && agent.isRetired() && agentNode.isIdle() && agentNode.isOnline()) {
            LOGGER.log(Level.INFO, "Agent {0} is retired, taking it offline to be deleted", agentNode.getName());
            agentNode.setTemporaryOfflineCause(new OfflineCause.IdleOfflineCause());
            return 1;
        }

        if (canRecycle) {
            LOGGER.log(Level.INFO, "Idle timeout reached for agent: {0}, action: {1}",
                    new Object[]{agentNode.getName(), agent.isShutdownOnIdle() ? "shutdown" : "delete"});

            Callable<Void> task = () -> {
                if (agent.isShutdownOnIdle()) {
                    LOGGER.log(Level.INFO, "Going to idleTimeout agent: {0}", agentNode.getName());
                    // blocked from the clean up once shut down, under the agent's lock, so that an agent being
                    // started again is neither shut down nor left blocked
                    agent.shutdownAndBlockCleanUp(Messages._Idle_Timeout_Shutdown());
                } else {
                    // blocked so that the clean up doesn't take it away while it is deleted
                    agent.blockCleanUpAction();
                    agent.deprovision(Messages._Idle_Timeout_Delete());
                }
                return null;
            };

            try {
                final int maxRetries = 3;
                final int waitInterval = 30;
                final int defaultTimeoutInSeconds = 30 * 60;
                executionEngine.executeAsync(deleteIfItFails(agent, task, new LinearRetryForAllExceptions(
                                maxRetries,
                                waitInterval,
                                defaultTimeoutInSeconds
                        )), new NoRetryStrategy());
            } catch (AzureCloudException ae) {
                LOGGER.log(Level.WARNING, String.format("Could not terminate or shutdown %s", agentNode.getName()), ae);
                // If we have an exception, set the agent for deletion.
                // It's unlikely we'll be able to shut it down properly ever.
                AzureVMAgent node = agentNode.getNode();
                if (node != null) {
                    node.setCleanUpAction(CleanUpAction.DELETE, Messages._Failed_Initial_Shutdown_Or_Delete());
                }
            } catch (Exception e) {
                LOGGER.log(Level.WARNING,
                        String.format("Exception occurred while calling timeout on node %s", agentNode.getName()), e);
                // If we have an exception, set the agent for deletion.
                // It's unlikely we'll be able to shut it down properly ever.
                AzureVMAgent node = agentNode.getNode();
                if (node != null) {
                    node.setCleanUpAction(CleanUpAction.DELETE, Messages._Failed_Initial_Shutdown_Or_Delete());
                }
            }
        }
        return 1;
    }

    /**
     * Runs the shutdown or deletion of an idle agent with its retries, and sets the agent for deletion if it still
     * fails: its clean up is blocked while it runs, so the clean up would otherwise never take the agent, whose VM
     * would keep running and count towards its template's virtual machines.
     */
    static Callable<Void> deleteIfItFails(AzureVMAgent agent, Callable<Void> task, RetryStrategy retryStrategy) {
        return () -> {
            try {
                new RetryTask<>(task, retryStrategy).call();
            } catch (AzureCloudException e) {
                LOGGER.log(Level.WARNING, String.format("Could not terminate or shutdown %s", agent.getNodeName()), e);
                agent.setCleanUpAction(CleanUpAction.DELETE, Messages._Failed_Initial_Shutdown_Or_Delete());
            }
            return null;
        };
    }

    /**
     * Keeps the agents of an open schedule, see AgentSchedule. The agent is taken out of the count before it is
     * retired, which happens later, so that the next check does not retire one agent too many.
     *
     * @return whether the agent may be retired
     */
    private static boolean keepsScheduledMinimum(AzureVMComputer computer, AzureVMAgent agent) {
        int minimum = currentMinimumAgents(agent);
        if (minimum == 0) {
            return true;
        }
        synchronized (AzureVMCloudRetensionStrategy.class) {
            if (countAgents(agent.getCloudName(), agent.getTemplate(), AzureVMCloudBaseRetentionStrategy::isUsable)
                    <= minimum) {
                return false;
            }
            computer.setAcceptingTasks(false);
            return true;
        }
    }

    /**
     * @return after how many hours an agent is deleted once idle, so that agents are replaced regularly, 0 for never
     */
    public int getMaxAgeHours() {
        return maxAgeHours;
    }

    @DataBoundSetter
    public void setMaxAgeHours(int maxAgeHours) {
        this.maxAgeHours = Math.max(maxAgeHours, 0);
    }

    public long getIdleTerminationMinutes() {
        return idleTerminationMinutes;
    }

    @Override
    public void start(AzureVMComputer azureComputer) {
        //TODO: check when this method is getting called and add code accordingly
        LOGGER.log(Level.INFO, "Starting azureComputer {0}",
                azureComputer.getDisplayName());
        azureComputer.connect(false);
        resetShutdownVMStatus(azureComputer.getNode());
    }

    @Override
    public DescriptorImpl getDescriptor() {
        return DESCRIPTOR;
    }

    @Override
    public boolean equals(Object o) {
        return this == o || o instanceof AzureVMCloudRetensionStrategy that
                && idleTerminationMinutes == that.idleTerminationMinutes
                && getSchedules().equals(that.getSchedules()) && getMaxUses() == that.getMaxUses()
                && maxAgeHours == that.maxAgeHours;
    }

    @Override
    public int hashCode() {
        return Objects.hash(idleTerminationMinutes, getSchedules(), getMaxUses(), maxAgeHours);
    }

    @Extension
    public static final DescriptorImpl DESCRIPTOR = new DescriptorImpl();

    @Symbol({"idle", "azureVMCloudRetentionStrategy"})
    public static class DescriptorImpl extends Descriptor<RetentionStrategy<?>> {
        @Override @NonNull
        public String getDisplayName() {
            return "Azure VM Idle Retention Strategy";
        }
    }

    @Extension
    public static class DescriptorVisibilityFilterImpl extends DescriptorVisibilityFilter {
        @Override
        public boolean filter(@CheckForNull Object context, @NonNull Descriptor descriptor) {
            return !(descriptor instanceof DescriptorImpl);
        }
    }
}
