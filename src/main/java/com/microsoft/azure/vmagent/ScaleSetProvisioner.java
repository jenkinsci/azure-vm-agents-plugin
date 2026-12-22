package com.microsoft.azure.vmagent;

import com.azure.resourcemanager.compute.models.OperatingSystemTypes;
import com.microsoft.azure.vmagent.exceptions.AzureCloudException;
import com.microsoft.azure.vmagent.scaleset.ScaleSetInstance;
import com.microsoft.azure.vmagent.scaleset.ScaleSetInstanceRegistry;
import com.microsoft.azure.vmagent.scaleset.ScaleSetService;
import com.microsoft.azure.vmagent.scaleset.UniformScaleSet;
import com.microsoft.azure.vmagent.util.FailureStage;
import com.microsoft.azure.vmagent.util.InitScriptFetcher;
import com.microsoft.azure.vmagent.util.PoolLock;
import hudson.Util;
import hudson.model.Computer;
import hudson.model.Node;
import hudson.slaves.NodeProvisioner.PlannedNode;
import java.io.IOException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.logging.Level;
import java.util.logging.Logger;
import jenkins.model.Jenkins;
import jenkins.slaves.JnlpAgentReceiver;
import org.jenkinsci.plugins.cloudstats.CloudStatistics;
import org.jenkinsci.plugins.cloudstats.ProvisioningActivity;
import org.jenkinsci.plugins.cloudstats.TrackedPlannedNode;

/**
 * Provisions the agents of a template from its existing Uniform scale set: scales the scale set out, and makes an
 * agent of each instance that was added.
 */
class ScaleSetProvisioner {

    private static final Logger LOGGER = Logger.getLogger(ScaleSetProvisioner.class.getName());

    private final AzureVMCloud cloud;

    private final AzureVMAgentTemplate template;

    private final ScaleSetInstanceRegistry registry;

    ScaleSetProvisioner(AzureVMCloud cloud, AzureVMAgentTemplate template) {
        this(cloud, template, ScaleSetInstanceRegistry.get());
    }

    ScaleSetProvisioner(AzureVMCloud cloud, AzureVMAgentTemplate template, ScaleSetInstanceRegistry registry) {
        this.cloud = cloud;
        this.template = template;
        this.registry = registry;
    }

    private ScaleSetService service() {
        return cloud.getServiceDelegate().getScaleSets();
    }

    /**
     * Plans the agents: one scale out adds all of their instances, then each agent is made of one of them.
     *
     * @param count              the number of agents, already counted towards the limits
     * @param plannedNodes       where the agents are added
     * @param isProvisionOutside whether the agents are not provisioned for builds, such as for a pool, so that
     *                           their provisioning is reported to the cloud statistics here
     */
    void provision(int count, List<PlannedNode> plannedNodes, boolean isProvisionOutside) {
        // how many instances of a failed scale out still exist, and so stay counted
        AtomicInteger remaining = new AtomicInteger();
        Future<List<ScaleSetInstance>> scaleOut = AzureVMCloud.getThreadPool().submit(() -> scaleOut(count,
                remaining));
        for (int i = 0; i < count; i++) {
            final int index = i;
            ProvisioningActivity.Id id = new ProvisioningActivity.Id(cloud.getCloudName(), template.getTemplateName());
            plannedNodes.add(new TrackedPlannedNode(id, template.getNoOfParallelJobs(),
                    Computer.threadPoolForRemoting.submit(() -> provisionAgent(id, scaleOut, index, remaining,
                            isProvisionOutside))));
        }
    }

    List<ScaleSetInstance> scaleOut(int count) throws AzureCloudException {
        return scaleOut(count, new AtomicInteger());
    }

    /**
     * Scales the scale set out, recording the instances that were added before anything else, so that the clean
     * up can delete them if Jenkins stops before they become agents.
     *
     * @return as many of the instances that were added as there are agents; any others were deleted
     */
    List<ScaleSetInstance> scaleOut(int count, AtomicInteger remaining) throws AzureCloudException {
        UniformScaleSet scaleSet = template.getScaleSet();
        if (scaleSet == null || scaleSet.getName() == null) {
            throw AzureCloudException.create("Template " + template.getTemplateName() + " has no scale set");
        }
        String resourceGroup = scaleSet.resolveResourceGroup(cloud.getResourceGroupName());
        List<ScaleSetInstance> found = new ArrayList<>();
        List<ScaleSetInstanceRegistry.PendingScaleOut> pending = new ArrayList<>();
        List<ScaleSetInstance> added;
        try {
            added = service().scaleOut(resourceGroup, scaleSet.getName(), count,
                    Duration.ofSeconds(cloud.getDeploymentTimeout()),
                    (scaleSetId, before) -> pending.add(registry.startScaleOut(cloud.getCloudName(),
                            template.getTemplateName(), resourceGroup, scaleSet.getName(), scaleSetId, before)),
                    instances -> {
                        found.addAll(instances);
                        registry.register(cloud.getCloudName(), template.getTemplateName(), instances,
                                pending.isEmpty() ? null : pending.get(0));
                    });
        } catch (AzureCloudException e) {
            LOGGER.log(Level.WARNING, "Could not scale out scale set " + scaleSet.getName(), e);
            int kept = 0;
            for (ScaleSetInstance instance : found) {
                if (!discard(instance)) {
                    kept++;
                }
            }
            remaining.set(kept);
            throw e;
        } finally {
            // when the instances it added could not be listed, the clean up finds them later
            pending.forEach(registry::abandon);
        }
        // such as an instance Azure added back for one deleted while the scale set was scaled out
        for (ScaleSetInstance extra : added.subList(Math.min(count, added.size()), added.size())) {
            LOGGER.log(Level.INFO, "Deleting scale set instance {0}, which is more than was asked for", extra);
            delete(extra);
        }
        return added.subList(0, Math.min(count, added.size()));
    }

    private Node provisionAgent(ProvisioningActivity.Id id, Future<List<ScaleSetInstance>> scaleOut, int index,
                                AtomicInteger remaining, boolean isProvisionOutside) throws AzureCloudException {
        try {
            PoolLock.provisionLock(template); // only locks out maintaining the pool
            if (isProvisionOutside) {
                CloudStatistics.ProvisioningListener.get().onStarted(id);
            }
            ScaleSetInstance instance;
            try {
                List<ScaleSetInstance> added = scaleOut.get();
                if (index >= added.size()) {
                    throw AzureCloudException.create(String.format("The scale set of template %s only had %d "
                            + "instances added", template.getTemplateName(), added.size()));
                }
                instance = added.get(index);
            } catch (InterruptedException | ExecutionException | AzureCloudException e) {
                // the agents of a failed scale out whose instances still exist leave them counted
                failed(null, e, FailureStage.DEPLOYMENT, index < remaining.get());
                throw AzureCloudException.create(e);
            }

            AzureVMAgent agent;
            ScaleSetService.InstanceDetails details;
            try {
                details = service().details(instance);
                agent = ScaleSetAgents.createAgent(id, template, cloud, instance, details);
            } catch (Exception e) {
                LOGGER.log(Level.SEVERE, "Failure creating the agent of scale set instance " + instance, e);
                failed(instance, e, FailureStage.PROVISIONING);
                throw AzureCloudException.create(e);
            }

            try {
                LOGGER.log(Level.FINE, "Adding agent {0} to Jenkins nodes", agent.getNodeName());
                // the clean up leaves the agent alone while it starts
                agent.blockCleanUpAction();
                try {
                    if (Jenkins.get().getNode(agent.getNodeName()) != null) {
                        // such as an agent of a scale set of the same name in another resource group
                        throw AzureCloudException.create("There is already a node named " + agent.getNodeName()
                                + "; scale sets used for agents need names of their own");
                    }
                    Jenkins.get().addNode(agent);
                    connect(agent, instance, details.osType());
                } finally {
                    agent.clearCleanUpAction();
                }
            } catch (Exception e) {
                LOGGER.log(Level.SEVERE, "Failure in post-provisioning for " + agent.getNodeName(), e);
                failed(instance, e, FailureStage.POSTPROVISIONING);
                try {
                    Jenkins.get().removeNode(agent);
                } catch (IOException removeException) {
                    LOGGER.log(Level.SEVERE, "Failure removing Jenkins node for " + agent.getNodeName(),
                            removeException);
                }
                throw AzureCloudException.create(e);
            }
            if (isProvisionOutside) {
                CloudStatistics.ProvisioningListener.get().onComplete(id, agent);
            }
            template.retrieveTemplateProvisionStrategy().success();
            return agent;
        } catch (AzureCloudException e) {
            if (isProvisionOutside) {
                CloudStatistics.ProvisioningListener.get().onFailure(id, e);
            }
            throw e;
        } finally {
            PoolLock.provisionUnlock(template);
        }
    }

    /**
     * Connects an SSH agent, or starts an inbound agent by running the init script on the instance with Run
     * Command, as the scale set model, the same for every instance, can't hold the agent's secret.
     */
    void connect(AzureVMAgent agent, ScaleSetInstance instance, OperatingSystemTypes osType) throws Exception {
        if (ScaleSetAgents.isSsh(template)) {
            Computer computer = agent.toComputer();
            if (computer != null) {
                computer.connect(false).get();
            }
            return;
        }
        String jenkinsUrl = Util.fixEmpty(Jenkins.get().getRootUrl());
        if (jenkinsUrl == null) {
            throw AzureCloudException.create("Jenkins URL must be set");
        }
        String secret = JnlpAgentReceiver.SLAVE_SECRET.mac(agent.getNodeName());
        String output = service().runScript(instance, osType, ScaleSetService.inboundStartScript(osType,
                InitScriptFetcher.templateScript(template), jenkinsUrl, agent.getNodeName(), secret),
                Duration.ofSeconds(cloud.getDeploymentTimeout()));
        LOGGER.log(Level.FINE, "The init script of {0} ran:\n{1}",
                new Object[]{agent.getNodeName(), output.replace(secret, "****")});
        // fail now rather than wait for an agent that a failed script didn't start
        ScaleSetService.checkInitScript(output, secret);
        cloud.waitUntilJNLPNodeIsOnline(agent);
    }

    /**
     * Deletes the instance of an agent that could not be provisioned, or keeps it for the template's "keep failed
     * deployments" setting, and updates the count of agents and the status of the template.
     */
    private void failed(ScaleSetInstance instance, Exception e, FailureStage stage) {
        failed(instance, e, stage, false);
    }

    /**
     * @param stillCounted whether an instance of the agent still exists without being given, so that it stays
     *                     counted
     */
    private void failed(ScaleSetInstance instance, Exception e, FailureStage stage, boolean stillCounted) {
        // an instance that is kept, or could not be deleted, still exists, and counts towards the limits until the
        // clean up deletes it
        boolean exists = stillCounted || instance != null && !discard(instance);
        if (!exists) {
            cloud.adjustApproximateVirtualMachineCount(-1, template);
        }
        template.handleTemplateProvisioningFailure(e.getMessage(), stage);
    }

    /**
     * Deletes an instance that won't become an agent, or keeps it if the template keeps them.
     *
     * @return whether it was deleted
     */
    private boolean discard(ScaleSetInstance instance) {
        if (template.isKeepFailedDeployments()) {
            LOGGER.log(Level.WARNING, "Keeping failed scale set instance {0}, delete it once done", instance);
            registry.keep(instance);
            return false;
        }
        return delete(instance);
    }

    /**
     * Deletes an instance; one that can't be deleted now stays recorded, for the clean up to delete later.
     *
     * @return whether it was deleted
     */
    private boolean delete(ScaleSetInstance instance) {
        try {
            service().deleteInstance(instance);
            registry.unregister(instance);
            return true;
        } catch (AzureCloudException e) {
            LOGGER.log(Level.WARNING, "Could not delete scale set instance " + instance
                    + ", the clean up deletes it later", e);
            return false;
        }
    }
}
