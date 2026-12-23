package com.microsoft.azure.vmagent;

import com.microsoft.azure.vmagent.util.CleanUpAction;
import com.microsoft.azure.vmagent.util.DynamicBufferCalculator;
import com.microsoft.azure.vmagent.util.TemplateUtil;
import edu.umd.cs.findbugs.annotations.CheckForNull;
import edu.umd.cs.findbugs.annotations.NonNull;
import hudson.Extension;
import hudson.model.Executor;
import hudson.model.ExecutorListener;
import hudson.model.Computer;
import hudson.model.Queue;
import hudson.model.Descriptor;
import hudson.model.DescriptorVisibilityFilter;
import hudson.slaves.Cloud;
import hudson.slaves.AbstractCloudComputer;
import hudson.slaves.OfflineCause;
import hudson.slaves.RetentionStrategy;
import org.jenkinsci.Symbol;
import org.kohsuke.stapler.DataBoundConstructor;
import org.kohsuke.stapler.DataBoundSetter;

import java.util.Objects;
import java.util.concurrent.TimeUnit;
import java.util.logging.Level;
import java.util.logging.Logger;

public class AzureVMCloudPoolRetentionStrategy extends AzureVMCloudBaseRetentionStrategy implements ExecutorListener {
    private static final long serialVersionUID = 1577788692L;

    private final long retentionMillis;

    private final int poolSize;

    private boolean singleUseAgents;

    /**
     * Minutes after which idle agents above the pool size are deleted, 0 to keep them while under the maximum.
     */
    private int idleTerminationMinutes;

    /**
     * Enable dynamic buffer sizing based on workload.
     */
    private boolean dynamicBufferEnabled;

    /**
     * Percentage of busy machines to keep as buffer (0-100).
     * E.g., if 10 machines are busy and bufferPercentage is 20, keep 2 idle machines ready.
     */
    private int bufferPercentage;

    /**
     * Minimum number of buffer machines to always have ready, regardless of percentage calculation.
     */
    private int minimumBuffer;

    /**
     * Maximum buffer size to prevent runaway scaling.
     */
    private int maximumBuffer;

    private static final long IDLE_LIMIT_MILLIS = TimeUnit.MINUTES.toMillis(1);

    private static final Logger LOGGER = Logger.getLogger(AzureVMManagementServiceDelegate.class.getName());

    /**
     * Default buffer percentage when dynamic buffer is enabled.
     */
    private static final int DEFAULT_BUFFER_PERCENTAGE = 10;

    /**
     * Maximum valid buffer percentage (100%).
     */
    private static final int MAX_BUFFER_PERCENTAGE = 100;

    @DataBoundConstructor
    public AzureVMCloudPoolRetentionStrategy(int retentionInHours, int poolSize) {
        retentionInHours = Math.max(retentionInHours, 0);
        this.retentionMillis = TimeUnit.HOURS.toMillis(retentionInHours);
        this.poolSize = Math.max(poolSize, 0);
        // Default values for dynamic buffer
        this.dynamicBufferEnabled = false;
        this.bufferPercentage = DEFAULT_BUFFER_PERCENTAGE;
        this.minimumBuffer = 0;
        this.maximumBuffer = Integer.MAX_VALUE;
    }

    @Override
    public long check(final AzureVMComputer agentComputer) {
        final AzureVMAgent agentNode = agentComputer.getNode();
        if (agentNode == null) {
            return 1;
        }
        // a new agent is kept while it is provisioned, such as while its init script runs
        if (AzureVMCloud.isProvisioning(agentNode)) {
            return 1;
        }
        // such as one whose init script a restart cut short, which the pool would otherwise keep
        if (takeOfflineIfRetired(agentComputer)) {
            return 1;
        }

        final Cloud cloud = agentNode.getCloud();
        if (cloud == null) {
            //cloud has changed
            LOGGER.log(Level.INFO, "Delete VM {0} for cloud not found", agentComputer);
            Computer.threadPoolForRemoting.submit(new Runnable() {
                @Override
                public void run() {
                    tryDeleteWhenIdle(agentComputer);
                }
            });
            return 1;
        }

        AzureVMCloud currentCloud = (AzureVMCloud) cloud;
        AzureVMAgentTemplate currentTemplate = null;
        boolean isContainsTemplate = false;
        for (AzureVMAgentTemplate template : currentCloud.getVmTemplates()) {
            if (template.getRetentionStrategy() instanceof AzureVMCloudPoolRetentionStrategy
                    && TemplateUtil.checkSame(template, agentNode.getTemplate())) {
                isContainsTemplate = true;
                currentTemplate = template;
                break;
            }
        }

        if (!isContainsTemplate) {
            //template has changed
            LOGGER.log(Level.INFO, "Delete VM {0} for template {1} not found",
                    new Object[] {agentComputer, agentNode.getTemplate().getTemplateName()});
            retireForChangedTemplate(agentComputer);
            Computer.threadPoolForRemoting.submit(new Runnable() {
                @Override
                public void run() {
                    tryDeleteWhenIdle(agentComputer);
                }
            });
            return 1;
        }

        if (retireIfRetentionTimeReached(agentComputer)) {
            Computer.threadPoolForRemoting.submit(new Runnable() {
                @Override
                public void run() {
                    tryDeleteWhenIdle(agentComputer);
                }
            });
            return 1;
        }

        final AzureVMCloudPoolRetentionStrategy currentStrategy =
                (AzureVMCloudPoolRetentionStrategy) currentTemplate.getRetentionStrategy();
        // the same size the maintenance task keeps, with the dynamic buffer, which needs to look at every agent
        final int currentPoolSize;
        if (currentStrategy.isDynamicBufferEnabled()) {
            final DynamicBufferCalculator.BufferMetrics metrics =
                    DynamicBufferCalculator.calculateBufferMetrics(agentNode.getCloudName(), currentTemplate);
            currentPoolSize =
                    currentStrategy.calculateEffectivePoolSize(metrics.busyMachines(), metrics.queuedItems());
        } else {
            currentPoolSize = currentStrategy.getScheduledPoolSize();
        }
        final long idleTerminationMillis = TimeUnit.MINUTES.toMillis(currentStrategy.getIdleTerminationMinutes());
        final int effectiveMaxVMs = currentTemplate.getEffectiveMaxVirtualMachinesLimit(
                currentCloud.getMaxVirtualMachinesLimit());

        Computer.threadPoolForRemoting.submit(new Runnable() {
            @Override
            public void run() {
                checkPoolSizeAndDelete(agentComputer, currentPoolSize, effectiveMaxVMs, idleTerminationMillis);
            }
        });

        return 1;
    }

    /**
     * Retires an agent older than the retention time, so that it stops taking builds and is deleted once its
     * builds finish. Without that an agent with several executors that is never fully idle was never replaced.
     * An agent a user took offline is kept for them, as the cleanup task does.
     *
     * @return whether the agent is past the retention time, and is to be deleted once idle
     */
    boolean retireIfRetentionTimeReached(AzureVMComputer agentComputer) {
        AzureVMAgent agentNode = agentComputer.getNode();
        if (agentNode == null || retentionMillis == 0 || agentComputer.isSetOfflineByUser()
                || System.currentTimeMillis() - agentNode.getCreationTime() <= retentionMillis) {
            return false;
        }
        if (!agentNode.isRetired()) {
            LOGGER.log(Level.INFO, "Agent {0} is past the pool retention time, deleting it when idle",
                    agentComputer.getName());
            agentComputer.setAcceptingTasks(false);
            agentNode.retire(Messages._Pool_Retention_Reached(getRetentionInHours()));
        }
        return true;
    }

    /**
     * Retires an agent whose template changed, so that it stops taking builds and is replaced once its builds finish:
     * otherwise a busy pool keeps agents with the old settings for as long as it stays busy. An agent a user took
     * offline is kept for them.
     */
    static void retireForChangedTemplate(AzureVMComputer agentComputer) {
        AzureVMAgent agentNode = agentComputer.getNode();
        if (agentNode == null || agentComputer.isSetOfflineByUser() || agentNode.isRetired()) {
            return;
        }
        agentComputer.setAcceptingTasks(false);
        agentNode.retire(Messages._Pool_Template_Changed());
    }

    private static void tryDeleteWhenIdle(final AzureVMComputer agentComputer) {
        tryDeleteWhenIdle(agentComputer, IDLE_LIMIT_MILLIS);
    }

    private static void tryDeleteWhenIdle(final AzureVMComputer agentComputer, long idleLimitMillis) {
        final AzureVMAgent agentNode = agentComputer.getNode();
        if (agentComputer.isIdle() && agentNode != null) {
            if (System.currentTimeMillis() - agentComputer.getIdleStartMilliseconds() > idleLimitMillis) {
                try {
                    // retired first, so that a restart during the deletion doesn't keep the agent
                    agentNode.retire(Messages._Idle_Timeout_Delete());
                    agentNode.blockCleanUpAction();
                    agentNode.deprovision(Messages._Idle_Timeout_Delete());
                } catch (Exception e) {
                    LOGGER.log(Level.WARNING,
                            String.format("Exception occurred while calling timeout on node %s",
                                    agentComputer.getName()), e);
                    // If we have an exception, set the agent for deletion.
                    // It's unlikely we'll be able to shut it down properly ever.
                    AzureVMAgent node = agentComputer.getNode();
                    if (node != null) {
                        node.setCleanUpAction(CleanUpAction.DELETE, Messages._Failed_Initial_Shutdown_Or_Delete());
                    }
                }

            }
        }
    }

    /**
     * Checks if the current VM count exceeds the allowed limit and deletes excess idle VMs.
     *
     * This allows:
     * - poolSize to act as the MINIMUM (maintained by AzureVMMaintainPoolTask)
     * - effectiveMaxVMs to act as the MAXIMUM (enforced here)
     *
     * @param agentComputer The computer to potentially delete
     * @param poolSize The minimum pool size (agents maintained by pool task)
     * @param effectiveMaxVMs The effective maximum VMs (from template.getEffectiveMaxVirtualMachinesLimit)
     * @param idleTerminationMillis how long agents above the pool size may be idle, 0 for no limit
     */
    static synchronized void checkPoolSizeAndDelete(
            AzureVMComputer agentComputer, int poolSize, int effectiveMaxVMs, long idleTerminationMillis) {
        AzureVMAgent templateAgentNode = agentComputer.getNode();
        if (templateAgentNode == null) {
            return;
        }

        // an agent a user took offline is kept for them, and does not count for the pool size
        if (agentComputer.getOfflineCause() instanceof OfflineCause.UserCause) {
            return;
        }
        // the limits are those of the cloud of the agent
        int count = countAgents(templateAgentNode.getCloudName(), templateAgentNode.getTemplate(), computer -> true);
        int usable = countAgents(templateAgentNode.getCloudName(), templateAgentNode.getTemplate(),
                AzureVMCloudBaseRetentionStrategy::isUsable);

        // Use the effective max if it's set and greater than poolSize, which every agent counts towards,
        // otherwise fall back to poolSize for backwards compatibility
        boolean maximum = effectiveMaxVMs < Integer.MAX_VALUE && effectiveMaxVMs > poolSize;
        int effectiveLimit = maximum ? effectiveMaxVMs : poolSize;

        if (maximum ? count > effectiveLimit : usable > effectiveLimit) {
            LOGGER.log(Level.INFO,
                    "Delete VM {0} for exceeding limit: count={1}, poolSize={2}, "
                            + "effectiveMaxVMs={3}, effectiveLimit={4}",
                    new Object[]{agentComputer, count, poolSize, effectiveMaxVMs, effectiveLimit});
            tryDeleteWhenIdle(agentComputer);
        } else if (usable > poolSize && idleTerminationMillis > 0) {
            tryDeleteWhenIdle(agentComputer, idleTerminationMillis);
        }
    }

    public long getRetentionInHours() {
        return TimeUnit.MILLISECONDS.toHours(retentionMillis);
    }

    public int getPoolSize() {
        return poolSize;
    }

    /**
     * @return the pool size now: the configured one, or the minimum of an open schedule if that is larger.
     */
    public int getScheduledPoolSize() {
        return Math.max(poolSize, getScheduledMinimumAgents());
    }

    public int getIdleTerminationMinutes() {
        return idleTerminationMinutes;
    }

    @DataBoundSetter
    public void setIdleTerminationMinutes(int idleTerminationMinutes) {
        this.idleTerminationMinutes = Math.max(idleTerminationMinutes, 0);
    }

    public boolean isDynamicBufferEnabled() {
        return dynamicBufferEnabled;
    }

    @DataBoundSetter
    public void setDynamicBufferEnabled(boolean dynamicBufferEnabled) {
        this.dynamicBufferEnabled = dynamicBufferEnabled;
    }

    public int getBufferPercentage() {
        return bufferPercentage;
    }

    @DataBoundSetter
    public void setBufferPercentage(int bufferPercentage) {
        this.bufferPercentage = Math.max(0, Math.min(MAX_BUFFER_PERCENTAGE, bufferPercentage));
    }

    public int getMinimumBuffer() {
        return minimumBuffer;
    }

    @DataBoundSetter
    public void setMinimumBuffer(int minimumBuffer) {
        this.minimumBuffer = Math.max(0, minimumBuffer);
    }

    public int getMaximumBuffer() {
        return maximumBuffer;
    }

    @DataBoundSetter
    public void setMaximumBuffer(int maximumBuffer) {
        this.maximumBuffer = maximumBuffer <= 0 ? Integer.MAX_VALUE : maximumBuffer;
    }

    /**
     * Calculates the effective pool size based on current workload.
     * If dynamic buffer is disabled, returns the static poolSize.
     * If enabled, calculates buffer based on busy machines and queue length.
     *
     * @param busyMachines  Number of currently busy machines for this template
     * @param queueLength   Number of items in queue matching this template's labels
     * @return The effective pool size (minimum idle machines to maintain)
     */
    public int calculateEffectivePoolSize(int busyMachines, int queueLength) {
        int basePoolSize = getScheduledPoolSize();
        if (!dynamicBufferEnabled) {
            return basePoolSize;
        }

        // Calculate buffer based on percentage of busy machines
        int percentageBuffer = (busyMachines * bufferPercentage) / MAX_BUFFER_PERCENTAGE;

        // Also consider queue length - if queue is growing, add buffer
        int queueBasedBuffer = (queueLength * bufferPercentage) / MAX_BUFFER_PERCENTAGE;

        // Take the larger of the two calculations
        int calculatedBuffer = Math.max(percentageBuffer, queueBasedBuffer);

        // Apply minimum and maximum constraints
        calculatedBuffer = Math.max(calculatedBuffer, minimumBuffer);
        calculatedBuffer = Math.min(calculatedBuffer, maximumBuffer);

        // The effective pool size is the base pool size plus the dynamic buffer
        return basePoolSize + calculatedBuffer;
    }

    @Override
    public void taskCompleted(Executor executor, Queue.Task task, long durationMS) {
        done(executor);
    }

    @Override
    public void taskCompletedWithProblems(Executor executor, Queue.Task task, long durationMS, Throwable problems) {
        done(executor);
    }

    public void done(Executor executor) {
        final AbstractCloudComputer<?> computer = (AbstractCloudComputer) executor.getOwner();
        if (!(computer instanceof AzureVMComputer)) {
            return;
        }
        done((AzureVMComputer) computer);
    }
    public void done(AzureVMComputer computer) {
        if (!isSingleUseAgents()) {
            return;
        }

        final AzureVMAgent agent = computer.getNode();
        if (agent == null) {
            return;
        }

        computer.setAcceptingTasks(false);
        if (agent.isShutdownOnIdle()) {
            LOGGER.log(Level.FINE, "Tagging VM to shutdown when idle: {0}",
                    computer.getName());
            agent.setCleanUpAction(CleanUpAction.SHUTDOWN, Messages._Build_Action_Shutdown_Agent());
        } else {
            LOGGER.log(Level.FINE, "Tagging VM to delete when idle: {0}", computer.getName());
            agent.setCleanUpAction(CleanUpAction.DELETE, Messages._Build_Action_Delete_Agent());
        }
    }

    public boolean isSingleUseAgents() {
        return this.singleUseAgents;
    }

    @DataBoundSetter
    public void setSingleUseAgents(boolean singleUseAgents) {
        this.singleUseAgents = singleUseAgents;
    }

    @Override
    public void start(AzureVMComputer azureComputer) {
        //TODO: check when this method is getting called and add code accordingly
        LOGGER.log(Level.INFO, "Starting azureComputer {0}", azureComputer.getDisplayName());
        azureComputer.connect(false);
        resetShutdownVMStatus(azureComputer.getNode());
    }

    @Override
    public DescriptorImpl getDescriptor() {
        return DESCRIPTOR;
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) {
            return true;
        }
        return o instanceof AzureVMCloudPoolRetentionStrategy that && retentionMillis == that.retentionMillis
                && poolSize == that.poolSize && singleUseAgents == that.singleUseAgents
                && dynamicBufferEnabled == that.dynamicBufferEnabled && bufferPercentage == that.bufferPercentage
                && minimumBuffer == that.minimumBuffer && maximumBuffer == that.maximumBuffer
                && idleTerminationMinutes == that.idleTerminationMinutes
                && getSchedules().equals(that.getSchedules()) && getMaxUses() == that.getMaxUses();
    }

    @Override
    public int hashCode() {
        return Objects.hash(retentionMillis, poolSize, singleUseAgents, dynamicBufferEnabled, bufferPercentage,
                minimumBuffer, maximumBuffer, idleTerminationMinutes, getSchedules(), getMaxUses());
    }

    @Extension
    public static final DescriptorImpl DESCRIPTOR = new DescriptorImpl();

    @Symbol("pool")
    public static class DescriptorImpl extends Descriptor<RetentionStrategy<?>> {
        @Override @NonNull
        public String getDisplayName() {
            return "Azure VM Pool Retention Strategy";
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
