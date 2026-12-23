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

        // the buffer depends on the busy agents and the queue, which needs to look at every agent
        final int effectivePoolSize;
        if (retentionStrategy.isDynamicBufferEnabled()) {
            DynamicBufferCalculator.BufferMetrics metrics = DynamicBufferCalculator.calculateBufferMetrics(
                    cloud.getCloudName(), template);
            effectivePoolSize = retentionStrategy.calculateEffectivePoolSize(
                    metrics.busyMachines(), metrics.queuedItems());
        } else {
            effectivePoolSize = retentionStrategy.getScheduledPoolSize();
        }

        int current = countUsableAgents(cloud, template);
        LOGGER.log(getNormalLoggingLevel(), "Template {0}: usable={1}, effectivePoolSize={2}",
                new Object[]{template.getTemplateName(), current, effectivePoolSize});
        topUp(cloud, template, effectivePoolSize - current, false);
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
        topUp(cloud, template, minimum - current, once);
    }

    /**
     * @return how many agents of the template in the cloud can run builds: not stopped, retiring or taken offline by
     *     a user
     */
    int countUsableAgents(AzureVMCloud cloud, AzureVMAgentTemplate template) {
        return AzureVMCloudBaseRetentionStrategy.countAgents(cloud.getCloudName(), template,
                AzureVMCloudBaseRetentionStrategy::isUsable);
    }

    /**
     * Starts stopped agents of the template, then creates new ones, within the limits.
     *
     * @param wanted how many more usable agents the template needs
     * @param once   whether only agents created with the once strategy count
     */
    private void topUp(AzureVMCloud cloud, AzureVMAgentTemplate template, int wanted, boolean once) {
        if (wanted <= 0) {
            return;
        }
        // neither stopped agents are started nor new ones created, as for agents provisioned for builds
        if (template.retrieveTemplateProvisionStrategy().isNoCapacity()) {
            LOGGER.log(Level.INFO, "Template {0} has no capacity in Azure for now, not provisioning its agents",
                    template.getTemplateName());
            return;
        }
        // agents stopped when idle are started first, they add themselves to Jenkins;
        // only agents that count towards the minimum once started
        wanted = cloud.reuseStoppedAgents(template, wanted, new ArrayList<>(),
                agent -> countsTowardsMinimum(cloud.getCloudName(), template, once, agent));
        if (template.getMaximumDeploymentSize() > 0) {
            wanted = Math.min(wanted, template.getMaximumDeploymentSize());
        }
        if (wanted > 0) {
            LOGGER.log(Level.INFO, "Provisioning {0} agents for template {1}",
                    new Object[]{wanted, template.getTemplateName()});
            provisionNodes(cloud, template, wanted);
        }
    }

    /**
     * @return whether the agent, once started again, counts towards the pool size or the minimum of a schedule of
     *     the template
     */
    static boolean countsTowardsMinimum(String cloudName, AzureVMAgentTemplate template, boolean once,
                                         AzureVMAgent agent) {
        return cloudName.equals(agent.getCloudName())
                && TemplateUtil.checkSame(agent.getTemplate(), template)
                && (!once || agent.getRetentionStrategy() instanceof AzureVMCloudOnceRetentionStrategy);
    }

    public void provisionNodes(AzureVMCloud cloud, AzureVMAgentTemplate template, int newAgents) {
        // as for agents provisioned for builds, see AzureVMCloud#isProvisionable
        if (template.retrieveTemplateProvisionStrategy().isNoCapacity()) {
            LOGGER.log(Level.INFO, "Template {0} has no capacity in Azure for now, not provisioning its agents",
                    template.getTemplateName());
            return;
        }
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
