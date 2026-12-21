package com.microsoft.azure.vmagent;

import com.microsoft.azure.vmagent.util.DynamicBufferCalculator;
import com.microsoft.azure.vmagent.util.PoolLock;
import com.microsoft.azure.vmagent.util.TemplateUtil;
import hudson.Extension;
import hudson.model.AsyncPeriodicWork;
import hudson.model.TaskListener;
import hudson.slaves.Cloud;
import jenkins.model.Jenkins;

import java.util.ArrayList;
import java.util.logging.Level;
import java.util.logging.Logger;

@Extension
public class AzureVMMaintainPoolTask extends AsyncPeriodicWork {

    private static final Logger LOGGER = Logger.getLogger(AzureVMMaintainPoolTask.class.getName());

    private static final int RECURRENCE_PERIOD_IN_MILLIS = 60 * 1000;

    public AzureVMMaintainPoolTask() {
        super("Azure VM Maintainer Pool Size");
    }

    public void maintain(AzureVMCloud cloud, AzureVMAgentTemplate template) {
        LOGGER.log(getNormalLoggingLevel(), "Starting to maintain template: {0}", template.getTemplateName());

        if (PoolLock.checkProvisionLock(template)) {
            LOGGER.log(getNormalLoggingLevel(), "Agents of template {0} is creating, check later", template);
            return;
        }

        AzureVMCloudPoolRetentionStrategy retentionStrategy =
                (AzureVMCloudPoolRetentionStrategy) template.getRetentionStrategy();

        // Calculate current metrics using the utility class
        DynamicBufferCalculator.BufferMetrics metrics =
                DynamicBufferCalculator.calculateBufferMetrics(template);

        // Calculate the effective pool size (static or dynamic based on configuration)
        final int effectivePoolSize = retentionStrategy.calculateEffectivePoolSize(
                metrics.busyMachines(),
                metrics.queuedItems());

        LOGGER.log(getNormalLoggingLevel(),
                "Template {0}: busy={1}, idle={2}, total={3}, queued={4}, effectivePoolSize={5}",
                new Object[]{
                        template.getTemplateName(),
                        metrics.busyMachines(),
                        metrics.idleMachines(),
                        metrics.totalMachines(),
                        metrics.queuedItems(),
                        effectivePoolSize
                });

        int currentSize = metrics.totalMachines();

        if (currentSize < effectivePoolSize) {
            // Determine how many nodes to provision
            int deploymentSize = effectivePoolSize - currentSize;
            if (template.getMaximumDeploymentSize() > 0 && deploymentSize > template.getMaximumDeploymentSize()) {
                deploymentSize = template.getMaximumDeploymentSize();
            }
            LOGGER.log(getNormalLoggingLevel(), "Prepare for provisioning {0} agents for template {1}",
                    new Object[]{deploymentSize, template.getTemplateName()});
            provisionNodes(cloud, template, deploymentSize);
        }
    }

    /**
     * Creates agents for the open schedules of a template with the idle or once retention strategy. With the once
     * strategy only agents that have not run a build count, as the others will be deleted.
     */
    void maintainSchedule(AzureVMCloud cloud, AzureVMAgentTemplate template,
                          AzureVMCloudBaseRetentionStrategy strategy) {
        int minimum = strategy.getScheduledMinimumAgents();
        if (minimum == 0 || PoolLock.checkProvisionLock(template)) {
            return;
        }
        boolean once = strategy instanceof AzureVMCloudOnceRetentionStrategy;
        int current = once
                ? AzureVMCloudOnceRetentionStrategy.countSpares(cloud.getCloudName(), template)
                : AzureVMCloudBaseRetentionStrategy.countAgents(cloud.getCloudName(), template,
                        AzureVMCloudBaseRetentionStrategy::isUsable);
        int wanted = minimum - current;
        if (wanted <= 0) {
            return;
        }
        // agents stopped when idle are started first, they add themselves to Jenkins
        // only agents that count towards the minimum once started
        wanted = cloud.reuseStoppedAgents(template, wanted, new ArrayList<>(),
                agent -> countsTowardsSchedule(cloud.getCloudName(), template, once, agent));
        if (template.getMaximumDeploymentSize() > 0) {
            wanted = Math.min(wanted, template.getMaximumDeploymentSize());
        }
        if (wanted > 0) {
            LOGGER.log(Level.INFO, "Provisioning {0} agents for the schedule of template {1}",
                    new Object[]{wanted, template.getTemplateName()});
            provisionNodes(cloud, template, wanted);
        }
    }

    /**
     * @return whether the agent, once started again, counts towards the minimum of the schedule of the template
     */
    static boolean countsTowardsSchedule(String cloudName, AzureVMAgentTemplate template, boolean once,
                                         AzureVMAgent agent) {
        return cloudName.equals(agent.getCloudName())
                && TemplateUtil.checkSame(agent.getTemplate(), template)
                && (!once || agent.getRetentionStrategy() instanceof AzureVMCloudOnceRetentionStrategy);
    }

    public void provisionNodes(AzureVMCloud cloud, AzureVMAgentTemplate template, int newAgents) {
        if (!template.retrieveTemplateProvisionStrategy().isVerifiedPass()) {
            AzureVMCloudVerificationTask.verify(cloud.getCloudName(), template.getTemplateName());
        }
        if (template.retrieveTemplateProvisionStrategy().isVerifiedPass()) {
            // within the limits of the template and the cloud, as for agents provisioned for builds
            synchronized (cloud) {
                newAgents = cloud.calculateNumberOfAgentsToRequest(template, newAgents);
                cloud.adjustApproximateVirtualMachineCount(newAgents, template);
            }
            if (newAgents == 0) {
                return;
            }
            cloud.doProvision(newAgents,
                    new ArrayList<>(),
                    template,
                    true
                    );
        } else {
            LOGGER.log(Level.WARNING, "Template {0} failed to verify, cannot be provisioned",
                    template.getTemplateName());
        }
    }

    @Override
    public void execute(TaskListener arg0) {
        if (Jenkins.get().isQuietingDown()) {
            // as for agents provisioned for builds
            return;
        }
        for (Cloud cloud : Jenkins.get().clouds) {
            if (cloud instanceof AzureVMCloud) {
                AzureVMCloud azureVMCloud = (AzureVMCloud) cloud;
                for (AzureVMAgentTemplate template : azureVMCloud.getVmTemplates()) {
                    // a disabled template provisions no agents, see AzureVMCloud#canProvision
                    if (template.isTemplateDisabled()) {
                        continue;
                    }
                    if (template.getRetentionStrategy() instanceof AzureVMCloudPoolRetentionStrategy) {
                        maintain(azureVMCloud, template);
                    } else if (template.getRetentionStrategy() instanceof AzureVMCloudBaseRetentionStrategy strategy
                            && !strategy.getSchedules().isEmpty()) {
                        maintainSchedule(azureVMCloud, template, strategy);
                    }
                }
            }
        }
    }

    @Override
    public long getRecurrencePeriod() {
        return RECURRENCE_PERIOD_IN_MILLIS;
    }

    @Override
    protected Level getNormalLoggingLevel() {
        return Level.FINE;
    }
}
