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

import com.azure.core.http.rest.PagedIterable;
import com.azure.resourcemanager.AzureResourceManager;
import com.azure.resourcemanager.compute.models.VirtualMachine;
import com.azure.resourcemanager.resources.models.Deployment;
import com.azure.resourcemanager.resources.models.GenericResource;
import com.microsoft.azure.vmagent.exceptions.AzureCloudException;
import com.microsoft.azure.vmagent.retry.DefaultRetryStrategy;
import com.microsoft.azure.vmagent.retry.NoRetryStrategy;
import com.microsoft.azure.vmagent.retry.RetryStrategy;
import com.microsoft.azure.vmagent.retry.RetryTask;
import com.microsoft.azure.vmagent.scaleset.ScaleSetInstanceRegistry;
import com.microsoft.azure.vmagent.util.AzureUtil;
import com.microsoft.azure.vmagent.util.CleanUpAction;
import com.microsoft.azure.vmagent.util.Constants;
import com.microsoft.azure.vmagent.util.ExecutionEngine;
import com.microsoft.azure.vmagent.util.TemplateUtil;
import edu.umd.cs.findbugs.annotations.CheckForNull;
import hudson.Extension;
import hudson.model.AsyncPeriodicWork;
import hudson.model.Computer;
import hudson.model.Label;
import hudson.model.Node;
import hudson.model.TaskListener;
import hudson.slaves.NodeProvisioner;
import jenkins.model.Jenkins;
import org.apache.commons.lang3.StringUtils;
import org.jenkinsci.plugins.cloudstats.CloudStatistics;
import org.jenkinsci.plugins.cloudstats.ProvisioningActivity;
import org.jenkinsci.plugins.cloudstats.TrackedItem;

import java.io.FileInputStream;
import java.io.FileNotFoundException;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.ObjectInputStream;
import java.io.ObjectOutputStream;
import java.io.Serializable;
import java.net.URI;
import java.nio.file.Paths;
import java.time.OffsetDateTime;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.PriorityQueue;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.logging.Level;
import java.util.logging.Logger;
import java.util.regex.Pattern;

import static com.microsoft.azure.vmagent.util.Constants.MILLIS_IN_MINUTE;

@Extension
public class AzureVMAgentCleanUpTask extends AsyncPeriodicWork {

    private static class DeploymentInfo implements Serializable {
        private static final long serialVersionUID = 888154365;

        DeploymentInfo(String cloudName,
                       String resourceGroupName,
                       String deploymentName,
                       String scriptUri,
                       int deleteAttempts,
                       boolean isUseEntraIdForStorageAccount) {
            this.cloudName = cloudName;
            this.deploymentName = deploymentName;
            this.resourceGroupName = resourceGroupName;
            this.scriptUri = scriptUri;
            this.attemptsRemaining = deleteAttempts;
            this.isUseEntraIdForStorageAccount = isUseEntraIdForStorageAccount;
        }

        String getCloudName() {
            return cloudName;
        }

        String getDeploymentName() {
            return deploymentName;
        }

        String getResourceGroupName() {
            return resourceGroupName;
        }

        String getScriptUri() {
            return scriptUri;
        }

        public boolean isUseEntraIdForStorageAccount() {
            return isUseEntraIdForStorageAccount;
        }

        boolean hasAttemptsRemaining() {
            return attemptsRemaining > 0;
        }

        void decrementAttemptsRemaining() {
            attemptsRemaining--;
        }

        private final String cloudName;
        private final String deploymentName;
        private final String resourceGroupName;
        private final String scriptUri;
        private int attemptsRemaining;
        private final boolean isUseEntraIdForStorageAccount;
    }

    private static final int CLEAN_TIMEOUT_IN_MINUTES = 15;
    private static final int RECURRENCE_PERIOD_IN_MILLIS = 5 * MILLIS_IN_MINUTE;  // 5 minutes

    /**
     * Whether a clean up is running, which can outlast the timeout {@link #execute} waits for.
     */
    private final AtomicBoolean running = new AtomicBoolean();

    private static final long SUCCESSFUL_DEPLOYMENT_TIMEOUT_IN_MINUTES = 60;
    private static final long FAILING_DEPLOYMENT_TIMEOUT_IN_MINUTES = 60 * 8;
    private static final int MAX_DELETE_ATTEMPTS = 3;
    private static final Logger LOGGER = Logger.getLogger(AzureVMAgentCleanUpTask.class.getName());

    public AzureVMAgentCleanUpTask() {
        super("Azure VM Agents Clean Task");
    }

    public static class DeploymentRegistrar {

        private static final String OUTPUT_FILE
                = Paths.get(loadProperty("JENKINS_HOME"), "deployment.out").toString();

        private static DeploymentRegistrar deploymentRegistrar = null;

        private ConcurrentLinkedQueue<DeploymentInfo> deploymentsToClean;

        protected DeploymentRegistrar() {
            try (ObjectInputStream ois = new ObjectInputStream(new FileInputStream(OUTPUT_FILE));) {
                deploymentsToClean = (ConcurrentLinkedQueue<DeploymentInfo>) ois.readObject();
            } catch (FileNotFoundException e) {
                LOGGER.log(Level.WARNING, "Cannot open deployment output file");
                deploymentsToClean = new ConcurrentLinkedQueue<>();
            } catch (Exception e) {
                LOGGER.log(Level.WARNING, "Cannot deserialize deploymentsToClean", e);
                deploymentsToClean = new ConcurrentLinkedQueue<>();
            }
        }

        public static synchronized DeploymentRegistrar getInstance() {
            if (deploymentRegistrar == null) {
                deploymentRegistrar = new DeploymentRegistrar();
            }
            return deploymentRegistrar;
        }

        public ConcurrentLinkedQueue<DeploymentInfo> getDeploymentsToClean() {
            return deploymentsToClean;
        }

        public void registerDeployment(String cloudName,
                                       String resourceGroupName,
                                       String deploymentName,
                                       String scriptUri,
                                       boolean isUseEntraIdForStorageAccount) {
            LOGGER.log(Level.FINE, "Registering deployment {0} in {1}",
                    new Object[]{deploymentName, resourceGroupName});
            DeploymentInfo newDeploymentToClean =
                    new DeploymentInfo(cloudName, resourceGroupName, deploymentName, scriptUri, MAX_DELETE_ATTEMPTS,
                            isUseEntraIdForStorageAccount);
            deploymentsToClean.add(newDeploymentToClean);

            syncDeploymentsToClean();
        }

        public synchronized void syncDeploymentsToClean() {
            try (ObjectOutputStream oos = new ObjectOutputStream(new FileOutputStream(OUTPUT_FILE));) {
                oos.writeObject(deploymentsToClean);
            } catch (FileNotFoundException e) {
                LOGGER.log(Level.WARNING, "Cannot open deployment output file" + OUTPUT_FILE);
            } catch (IOException e) {
                LOGGER.log(Level.WARNING, "Serialize failed", e);
            }
        }

        public AzureUtil.DeploymentTag getDeploymentTag() {
            return new AzureUtil.DeploymentTag();
        }
    }

    public void cleanDeployments() {
        cleanDeployments(SUCCESSFUL_DEPLOYMENT_TIMEOUT_IN_MINUTES, FAILING_DEPLOYMENT_TIMEOUT_IN_MINUTES);
    }

    public void cleanDeployments(long successTimeoutInMinutes, long failTimeoutInMinutes) {
        LOGGER.log(getNormalLoggingLevel(), "Cleaning deployments");
        // Walk the queue, popping and pushing until we reach an item that we've already
        // dealt with or the queue is empty.
        DeploymentInfo firstBackInQueue = null;
        ConcurrentLinkedQueue<DeploymentInfo> deploymentsToClean
                = DeploymentRegistrar.getInstance().getDeploymentsToClean();
        while (!deploymentsToClean.isEmpty() && firstBackInQueue != deploymentsToClean.peek()) {
            DeploymentInfo info = deploymentsToClean.remove();

            LOGGER.log(getNormalLoggingLevel(), "Checking deployment {0}", info.getDeploymentName());

            AzureVMCloud cloud = getCloud(info.getCloudName());

            if (cloud == null) {
                // Cloud could have been deleted, skip
                continue;
            }

            try {
                final AzureResourceManager azureClient = cloud.getAzureClient();
                final AzureVMManagementServiceDelegate delegate = cloud.getServiceDelegate();

                // This will throw if the deployment can't be found.  This could happen in a couple instances
                // 1) The deployment has already been deleted
                // 2) The deployment doesn't exist yet (race between creating the deployment and it
                //    being accepted by Azure.
                // To avoid this, we implement a retry.  If we hit an exception, we will decrement the number
                // of retries.  If we hit 0, we remove the deployment from our list.
                Deployment deployment = azureClient.deployments().
                        getByResourceGroup(info.getResourceGroupName(), info.getDeploymentName());

                if (deployment == null) {
                    LOGGER.log(getNormalLoggingLevel(), "Deployment " + info.getDeploymentName()
                           + " not found, skipping");
                    continue;
                }

                OffsetDateTime deploymentTime = deployment.timestamp();

                LOGGER.log(getNormalLoggingLevel(), "Deployment created on {0}", deploymentTime.toString());
                long diffTimeInMinutes = ChronoUnit.MINUTES
                        .between(deploymentTime, OffsetDateTime.now());

                String state = deployment.provisioningState();

                if (!state.equalsIgnoreCase("succeeded") && diffTimeInMinutes > failTimeoutInMinutes) {
                    LOGGER.log(getNormalLoggingLevel(), "Failed deployment older than {0} minutes, deleting",
                            failTimeoutInMinutes);
                    // Delete the deployment
                    azureClient.deployments()
                            .deleteByResourceGroup(info.getResourceGroupName(), info.getDeploymentName());
                    if (StringUtils.isNotBlank(info.scriptUri)) {
                        delegate.getStorage().removeBlob(new URI(info.scriptUri), info.getResourceGroupName(),
                                info.isUseEntraIdForStorageAccount());
                    }
                } else if (state.equalsIgnoreCase("succeeded")
                        && diffTimeInMinutes > successTimeoutInMinutes) {
                    LOGGER.log(getNormalLoggingLevel(), "Successful deployment older than {0} minutes, deleting",
                            successTimeoutInMinutes);
                    // Delete the deployment
                    azureClient.deployments()
                            .deleteByResourceGroup(info.getResourceGroupName(), info.getDeploymentName());
                    if (StringUtils.isNotBlank(info.scriptUri)) {
                        delegate.getStorage().removeBlob(new URI(info.scriptUri), info.getResourceGroupName(),
                                info.isUseEntraIdForStorageAccount());
                    }
                } else {
                    LOGGER.log(getNormalLoggingLevel(), "Deployment newer than timeout, keeping");

                    if (firstBackInQueue == null) {
                        firstBackInQueue = info;
                    }
                    // Put it back
                    deploymentsToClean.add(info);
                }
            } catch (Exception e) {
                LOGGER.log(Level.WARNING, String.format("Failed to get/delete deployment: %s",
                        info.getDeploymentName()), e);
                // Check the number of attempts remaining. If greater than 0, decrement
                // and add back into the queue.
                if (info.hasAttemptsRemaining()) {
                    info.decrementAttemptsRemaining();

                    if (firstBackInQueue == null) {
                        firstBackInQueue = info;
                    }

                    // Put it back in the queue for another attempt
                    deploymentsToClean.add(info);
                }
            }
        }
        DeploymentRegistrar.getInstance().syncDeploymentsToClean();

        LOGGER.log(getNormalLoggingLevel(), "Done cleaning deployments");
    }

    /* There are some edge-cases where we might lose track of the provisioned resources:
        1. the process stops right after we start provisioning
        2. some Azure error blocks us from deleting the resource
       This method will look into the resource group and remove all resources that have our tag
       and are not accounted for.
    */
    public void cleanLeakedResources() {
        Jenkins instance = Jenkins.getInstanceOrNull();
        LOGGER.log(getNormalLoggingLevel(), "Beginning");
        if (instance == null) {
            LOGGER.log(getNormalLoggingLevel(), "Skipped as no Jenkins instance");
            return;
        }
        for (AzureVMCloud cloud : instance.clouds.getAll(AzureVMCloud.class)) {
            cleanLeakedResources(cloud, cloud.getResourceGroupName(), DeploymentRegistrar.getInstance());
        }
        LOGGER.log(getNormalLoggingLevel(), "Completed");
    }

    public List<String> getValidVMs() {
        List<String> vms = new ArrayList<>();
        Jenkins instance = Jenkins.getInstanceOrNull();
        if (instance != null) {
            for (Computer computer : instance.getComputers()) {
                if (computer instanceof AzureVMComputer) {
                        vms.add(computer.getName());
                }
            }
        }

        return vms;
    }

    /**
     * Whether a resource belongs to a VM: the VM it is tagged with, or for a resource deployed before resources were
     * tagged with their VM, one of the names the deployment gives the VM's resources.
     *
     * @param vmName the name of the VM
     * @param resourceName the name of the resource
     * @param tags the resource's tags
     * @return whether the resource belongs to the VM
     */
    static boolean isResourceOf(String vmName, String resourceName, @CheckForNull Map<String, String> tags) {
        String owner = tags == null ? null : tags.get(Constants.AZURE_VM_NAME_TAG_NAME);
        if (owner != null) {
            return owner.equalsIgnoreCase(vmName);
        }
        if (resourceName == null) {
            return false;
        }
        String name = resourceName.toLowerCase(Locale.ROOT);
        String vm = vmName.toLowerCase(Locale.ROOT);
        return name.equals(vm) || name.equals(vm + "nic") || name.equals(vm + "ipname")
                || name.matches(Pattern.quote(vm) + "_datadisk\\d+")
                // the name Azure gives an OS disk the VM creates
                || name.startsWith(vm + "_osdisk_");
    }

    /**
     * @return the names of the VMs, from failed deployments, of the templates that keep them, of any of the clouds:
     *     clouds can share a resource group, and each one cleans up the others' leaked resources too
     */
    static List<String> keptVirtualMachines(Iterable<AzureVMCloud> clouds, Iterable<GenericResource> resources) {
        // cloud name, then template name
        Set<List<String>> keeping = new HashSet<>();
        for (AzureVMCloud cloud : clouds) {
            for (AzureVMAgentTemplate template : cloud.getVmTemplates()) {
                if (template.isKeepFailedDeployments()) {
                    keeping.add(List.of(cloud.getCloudName(), template.getTemplateName()));
                }
            }
        }
        List<String> kept = new ArrayList<>();
        if (keeping.isEmpty()) {
            return kept;
        }
        for (GenericResource resource : resources) {
            Map<String, String> tags = resource.tags();
            if (StringUtils.containsIgnoreCase(resource.type(), "virtualMachines") && tags != null
                    && tags.get(Constants.AZURE_CLOUD_TAG_NAME) != null
                    && tags.get(Constants.AZURE_TEMPLATE_TAG_NAME) != null
                    && keeping.contains(List.of(tags.get(Constants.AZURE_CLOUD_TAG_NAME),
                            tags.get(Constants.AZURE_TEMPLATE_TAG_NAME)))) {
                kept.add(resource.name());
            }
        }
        return kept;
    }

    public void cleanLeakedResources(
            AzureVMCloud cloud,
            String resourceGroup,
            DeploymentRegistrar deploymentRegistrar) {
        try {
            final List<String> validVMs = getValidVMs();
            final AzureResourceManager azureClient = cloud.getAzureClient();

            if (azureClient == null) {
                LOGGER.log(getNormalLoggingLevel(),
                        "cleanLeakedResources: Skipping cleanup as cloud is not configured with a "
                                + "valid credential");
                return;
            }

            final AzureVMManagementServiceDelegate serviceDelegate = cloud.getServiceDelegate();
            // can't use listByTag because for some reason that method strips all the tags from the outputted resources
            // (https://github.com/Azure/azure-sdk-for-java/issues/1436)
            final PagedIterable<GenericResource> resources = azureClient.genericResources()
                    .listByResourceGroup(resourceGroup);


            if (resources == null || !resources.iterator().hasNext()) {
                LOGGER.log(getNormalLoggingLevel(), "cleanLeakedResources: No resources found in rg: "
                    + resourceGroup);
                return;
            }
            // the VMs of failed deployments are kept for templates that ask for it, with their disks and network
            Jenkins jenkins = Jenkins.getInstanceOrNull();
            validVMs.addAll(keptVirtualMachines(
                    jenkins == null ? List.of(cloud) : jenkins.clouds.getAll(AzureVMCloud.class), resources));

            final PriorityQueue<GenericResource> resourcesMarkedForDeletion = new PriorityQueue<>(10,
                    new Comparator<GenericResource>() {
                        @Override
                        public int compare(GenericResource o1, GenericResource o2) {
                            int o1Priority = getPriority(o1);
                            int o2Priority = getPriority(o2);
                            if (o1Priority == o2Priority) {
                                return 0;
                            }
                            return (o1Priority < o2Priority) ? -1 : 1;
                        }

                        private int getPriority(GenericResource resource) {
                            //suppress magic number check
                            //CHECKSTYLE:OFF
                            final String type = resource.type();
                            if (StringUtils.containsIgnoreCase(type, "virtualMachine")) {
                                return 1;
                            }
                            if (StringUtils.containsIgnoreCase(type, "networkInterface")) {
                                return 2;
                            }
                            if (StringUtils.containsIgnoreCase(type, "IPAddress")) {
                                return 3;
                            }
                            return 4;
                            //CHECKSTYLE:ON
                        }
                    });

            LOGGER.log(getNormalLoggingLevel(), String.format("cleanLeakedResources: beginning to look at leaked "
                + "resources in rg: %s", resourceGroup));
            for (GenericResource resource : resources) {
                final Map<String, String> tags = resource.tags();
                if (!tags.containsKey(Constants.AZURE_RESOURCES_TAG_NAME)
                        || !deploymentRegistrar.getDeploymentTag().matches(
                        new AzureUtil.DeploymentTag(tags.get(Constants.AZURE_RESOURCES_TAG_NAME)))) {
                    continue;
                }
                boolean shouldSkipDeletion = false;
                for (String validVM : validVMs) {
                    if (isResourceOf(validVM, resource.name(), tags)) {
                        shouldSkipDeletion = true;
                        break;
                    }
                }
                // we're not removing storage accounts of networks - someone else might be using them;
                // nor scale sets, which are created outside the plugin, the plugin only deletes instances it added
                if (shouldSkipDeletion
                        || StringUtils.containsIgnoreCase(resource.type(), "StorageAccounts")
                        || StringUtils.containsIgnoreCase(resource.type(), "virtualNetworks")
                        || StringUtils.containsIgnoreCase(resource.type(), "virtualMachineScaleSets")) {
                    continue;
                }
                resourcesMarkedForDeletion.add(resource);
            }

            LOGGER.log(getNormalLoggingLevel(), String.format("cleanLeakedResources: %d resources marked for deletion",
                    resourcesMarkedForDeletion.size()));

            while (!resourcesMarkedForDeletion.isEmpty()) {
                try {
                    final GenericResource resource = resourcesMarkedForDeletion.poll();
                    if (resource == null) {
                        LOGGER.log(getNormalLoggingLevel(), "cleanLeakedResources: resource was null continuing");
                        continue;
                    }
                    LOGGER.log(getNormalLoggingLevel(),
                        "cleanLeakedResources: looking at {0} from resource group {1}",
                        new Object[]{resource.name(), resourceGroup});

                    String managedOsDiskId = null;
                    if (StringUtils.containsIgnoreCase(resource.type(), "virtualMachine")) {
                        LOGGER.log(getNormalLoggingLevel(),
                            "cleanLeakedResources: retrieving VM {0} from resource group {1}",
                            new Object[]{resource.name(), resourceGroup});
                        VirtualMachine virtualMachine = azureClient.virtualMachines().getById(resource.id());
                        managedOsDiskId = virtualMachine.osDiskId();
                        LOGGER.log(getNormalLoggingLevel(),
                            "cleanLeakedResources: completed retrieving VM {0} from resource group {1}",
                            new Object[]{resource.name(), resourceGroup});
                    }

                    LOGGER.log(getNormalLoggingLevel(),
                            "cleanLeakedResources: deleting {0} from resource group {1}",
                            new Object[]{resource.name(), resourceGroup});
                    azureClient.genericResources().deleteById(resource.id());
                    if (managedOsDiskId != null) {
                        azureClient.disks().deleteById(managedOsDiskId);
                        serviceDelegate.removeImage(azureClient, resource.name(), resourceGroup);
                    }
                    LOGGER.log(getNormalLoggingLevel(),
                        "cleanLeakedResources: deleted {0} from resource group {1}",
                        new Object[]{resource.name(), resourceGroup});
                } catch (Exception e) {
                    LOGGER.log(Level.WARNING, "Failed to clean resource ", e);
                }
            }
        } catch (Exception e) {
            // No need to throw exception back, just log and move on.
            LOGGER.log(Level.WARNING, "Failed to clean leaked resources ", e);
        }
    }

    private void cleanVMs() {
        cleanVMs(new ExecutionEngine());
    }

    /**
     * Runs the clean up action of an agent, as it is when the task runs, which can be after the agent was queued.
     */
    static Callable<Void> cleanUpTask(AzureVMAgent agentNode, Level level) {
        return () -> {
            // checked again, as a retry can run much later
            if (AzureVMCloud.isProvisioning(agentNode)) {
                return null;
            }
            Computer computer = agentNode.toComputer();
            if (computer != null && !computer.isIdle()) {
                // such as an agent started again for a build since it was queued
                LOGGER.log(level, "Leaving {0}, which is running a build", agentNode.getDisplayName());
            } else if (agentNode.getCleanUpAction() == CleanUpAction.DELETE) {
                LOGGER.log(level, "Deleting {0}", agentNode.getDisplayName());
                agentNode.deprovision(agentNode.getCleanUpReason());
            } else if (agentNode.getCleanUpAction() == CleanUpAction.SHUTDOWN) {
                LOGGER.log(level, "Shutting down {0}", agentNode.getDisplayName());
                // kept from the clean up once shut down, so that it isn't deleted
                agentNode.shutdownAndBlockCleanUp(agentNode.getCleanUpReason());
            } else {
                // changed since the agent was queued, such as by a stopped agent being started again
                LOGGER.log(level, "Leaving {0}, whose clean up action is now {1}",
                        new Object[]{agentNode.getDisplayName(), agentNode.getCleanUpAction()});
            }
            return null;
        };
    }

    /** The agents whose shutdown or deletion is queued or running. */
    private static final Set<String> AGENTS_BEING_CLEANED = ConcurrentHashMap.newKeySet();

    /**
     * Runs an agent's shutdown or deletion, with its retries, unless the previous one for that agent hasn't
     * finished: it may be waiting for the agent, and a later clean up must not queue it again.
     *
     * @return the queued task, or null if the agent's previous one hasn't finished
     */
    static Future<Void> submitOnce(ExecutionEngine executionEngine, String agentName, Callable<Void> task,
                                   RetryStrategy retryStrategy) throws AzureCloudException {
        if (!AGENTS_BEING_CLEANED.add(agentName)) {
            return null;
        }
        try {
            Callable<Void> retried = new RetryTask<>(task, retryStrategy);
            // retried here rather than by the engine, so that the agent is released once all the attempts are done
            return executionEngine.executeAsync(() -> {
                try {
                    return retried.call();
                } finally {
                    AGENTS_BEING_CLEANED.remove(agentName);
                }
            }, new NoRetryStrategy());
        } catch (AzureCloudException | RuntimeException | Error e) {
            // such as no thread for the task: the agent must not stay claimed by a task that never runs
            AGENTS_BEING_CLEANED.remove(agentName);
            throw e;
        }
    }

    /**
     * @return whether the agent's shutdown or deletion is queued or running
     */
    static boolean isBeingCleanedUp(String agentName) {
        return AGENTS_BEING_CLEANED.contains(agentName);
    }

    /**
     * Sets a stopped agent for deletion when its template changed so that its VM can't be started again for it,
     * such as when the template's public IP prefix changed: kept, it would still count towards the template's
     * virtual machines, and could keep the template from deploying new ones.
     *
     * @return whether the agent was set for deletion
     */
    static boolean deleteIfItCantBeStartedAgain(AzureVMAgent agent) {
        AzureVMAgentTemplate deployedWith = agent.getTemplate();
        AzureVMCloud cloud = agent.getCloud();
        if (!agent.isEligibleForReuse() || AzureVMCloud.isStarting(agent) || deployedWith == null || cloud == null) {
            return false;
        }
        AzureVMAgentTemplate template = cloud.getAzureAgentTemplate(deployedWith.getTemplateName());
        if (template == null || TemplateUtil.canStartAgainFor(deployedWith, template)) {
            return false;
        }
        LOGGER.log(Level.INFO, "Deleting the stopped agent {0}, which can't be started again for its changed"
                + " template", agent.getDisplayName());
        agent.setEligibleForReuse(false);
        agent.setCleanUpAction(CleanUpAction.DELETE, Messages._Stopped_Agent_Template_Changed());
        return true;
    }

    void cleanVMs(ExecutionEngine executionEngine) {
        LOGGER.log(getNormalLoggingLevel(), "Beginning");
        for (Computer computer : Jenkins.get().getComputers()) {
            if (computer instanceof AzureVMComputer azureComputer) {
                final AzureVMAgent agentNode = azureComputer.getNode();

                // If the machine is not offline, then don't do anything.
                if (!azureComputer.isOffline()) {
                    continue;
                }

                if (agentNode == null) {
                    LOGGER.log(getNormalLoggingLevel(), "Node {0} is missing, skipping",
                            azureComputer.getDisplayName());
                    continue;
                }

                // Even if offline, a machine that has been temporarily marked offline
                // should stay (this could be for investigation).
                if (azureComputer.isSetOfflineByUser()) {
                    LOGGER.log(getNormalLoggingLevel(), "Node {0} was set offline by user, skipping",
                            agentNode.getDisplayName());
                    continue;
                }

                deleteIfItCantBeStartedAgain(agentNode);

                // If the machine is in "keep" state, skip
                if (agentNode.isCleanUpBlocked()) {
                    LOGGER.log(getNormalLoggingLevel(), "Node {0} blocked to cleanup", agentNode.getDisplayName());
                    continue;
                }

                // nor while its previous shutdown or deletion runs: the node must stay until that finishes, even if
                // its VM looks gone
                if (isBeingCleanedUp(agentNode.getNodeName())) {
                    LOGGER.log(getNormalLoggingLevel(), "{0} is still being cleaned up", agentNode.getDisplayName());
                    continue;
                }

                // nor while it is launched for the first time, whose failure is handled by provisioning
                if (AzureVMCloud.isProvisioning(agentNode)) {
                    LOGGER.log(getNormalLoggingLevel(), "{0} is still being provisioned", agentNode.getDisplayName());
                    continue;
                }

                // Check if the virtual machine exists.  If not, it could have been
                // deleted in the background.  Remove from Jenkins if that is the case.
                if (!AzureVMManagementServiceDelegate.virtualMachineExists(agentNode)) {
                    LOGGER.log(getNormalLoggingLevel(),
                            "Node {0} doesn't exist, removing",
                            agentNode.getDisplayName());
                    try {
                        Jenkins.get().removeNode(agentNode);
                    } catch (IOException e) {
                        LOGGER.log(Level.WARNING,
                                "Node {0} could not be removed: {1}",
                                new Object[]{agentNode.getDisplayName(), e.getMessage()});
                    }
                    continue;
                }

                // If the machine is not idle, don't do anything.
                // Could have been taken offline by the plugin while still running
                // builds.
                if (!azureComputer.isIdle()) {
                    continue;
                }

                // Machine exists but is in either DELETE or SHUTDOWN state.
                // Execute that action.
                Callable<Void> task = cleanUpTask(agentNode, getNormalLoggingLevel());

                try {
                    final int maxRetries = 3;
                    final int waitInterval = 10;
                    final int defaultTimeOutInSeconds = 30 * 60;
                    if (submitOnce(executionEngine, agentNode.getNodeName(), task, new DefaultRetryStrategy(
                            maxRetries,
                            waitInterval,
                            defaultTimeOutInSeconds
                    )) == null) {
                        LOGGER.log(getNormalLoggingLevel(), "{0} is still being cleaned up",
                                agentNode.getDisplayName());
                    }
                } catch (AzureCloudException exception) {
                    // No need to throw exception back, just log and move on.
                    LOGGER.log(Level.WARNING, "Failed to shutdown/delete " + agentNode.getDisplayName(),
                            exception);
                    // In case the node had a non-delete cleanup action before,
                    // set the cleanup action to delete
                    agentNode.setCleanUpAction(CleanUpAction.DELETE, Messages._Failed_Initial_Shutdown_Or_Delete());
                }
            }
        }
        LOGGER.log(getNormalLoggingLevel(), "Completed");
    }

    /**
     * Deletes the scale set instances the plugin added that have no agent, such as when Jenkins stopped while
     * provisioning them, and forgets the instances that no longer exist.
     */
    void cleanScaleSetInstances() {
        Jenkins jenkins = Jenkins.getInstanceOrNull();
        if (jenkins == null) {
            return;
        }
        ScaleSetAgents.cleanUp(jenkins.clouds.getAll(AzureVMCloud.class),
                ScaleSetAgents.attachedInstances(jenkins.getNodes()), ScaleSetInstanceRegistry.get(),
                System.currentTimeMillis());
    }

    public void cleanCloudStatistics() {
        Jenkins jenkins = Jenkins.get();
        LOGGER.log(getNormalLoggingLevel(), "Beginning");

        Set<ProvisioningActivity.Id> plannedNodesSet = new HashSet<>();
        for (NodeProvisioner.PlannedNode node : jenkins.unlabeledNodeProvisioner.getPendingLaunches()) {
            if (node instanceof TrackedItem) {
                plannedNodesSet.add(((TrackedItem) node).getId());
            }
        }
        for (Label l : jenkins.getLabels()) {
            for (NodeProvisioner.PlannedNode node : l.nodeProvisioner.getPendingLaunches()) {
                if (node instanceof TrackedItem) {
                    plannedNodesSet.add(((TrackedItem) node).getId());
                }
            }
        }

        for (Node node : jenkins.getNodes()) {
            if (node instanceof TrackedItem) {
                plannedNodesSet.add(((TrackedItem) node).getId());
            }
        }

        Collection<ProvisioningActivity> activities = CloudStatistics.get().getNotCompletedActivities();
        for (ProvisioningActivity activity : activities) {
            if (activity.getCurrentPhase().equals(ProvisioningActivity.Phase.PROVISIONING)
                    && !plannedNodesSet.contains(activity.getId())) {
                Exception e = new Exception(String.format("Node %s has lost. Mark as failure",
                        activity.getId()));
                CloudStatistics.ProvisioningListener.get().onFailure(activity.getId(), e);
            }
        }
        LOGGER.log(getNormalLoggingLevel(), "Completed");
    }

    public AzureVMCloud getCloud(String cloudName) {
        return Jenkins.getInstanceOrNull() == null ? null : (AzureVMCloud) Jenkins.get().getCloud(cloudName);
    }

    private void clean() {
        cleanVMs();
        // Clean up the deployments
        cleanDeployments();

        cleanLeakedResources();

        cleanScaleSetInstances();

        cleanCloudStatistics();
    }

    @Override
    public void execute(TaskListener arg0) throws InterruptedException {
        execute(this::clean, CLEAN_TIMEOUT_IN_MINUTES, TimeUnit.MINUTES);
    }

    /**
     * Runs the clean up and waits for it, for at most the timeout. A clean up still running after the timeout
     * is left to finish, rather than interrupted halfway through deleting something, and runs that start before
     * it finishes are skipped, so that two clean ups never work on the same agents and deployments.
     */
    void execute(Runnable cleanUp, long timeout, TimeUnit unit) throws InterruptedException {
        if (!running.compareAndSet(false, true)) {
            LOGGER.log(Level.WARNING, "The previous clean up is still running, skipping this one");
            return;
        }
        LOGGER.log(getNormalLoggingLevel(), "Start");

        Callable<Void> callClean = () -> {
            try {
                cleanUp.run();
            } finally {
                running.set(false);
            }
            return null;
        };

        Future<Void> result;
        try {
            result = AzureVMCloud.getThreadPool().submit(callClean);
        } catch (RuntimeException | Error e) {
            running.set(false);
            throw e;
        }

        try {
            LOGGER.log(getNormalLoggingLevel(), String.format("Running clean with %s %s timeout", timeout,
                    unit.toString().toLowerCase(Locale.ROOT)));
            // Get will block until time expires or until task completes
            result.get(timeout, unit);
        } catch (ExecutionException executionException) {
            LOGGER.log(Level.SEVERE,
                    "Got execution exception while cleaning",
                    executionException);
        } catch (TimeoutException timeoutException) {
            LOGGER.log(Level.SEVERE,
                    "Hit timeout while cleaning, later clean ups are skipped until it finishes",
                    timeoutException);
        } catch (InterruptedException e) {
            throw e;
        } catch (Exception others) {
            LOGGER.log(Level.SEVERE, "Hit other exception while cleaning", others);
        }

        LOGGER.log(getNormalLoggingLevel(), "End");
    }

    @Override
    public long getRecurrencePeriod() {
        return RECURRENCE_PERIOD_IN_MILLIS;
    }

    @Override
    protected Level getNormalLoggingLevel() {
        return Level.FINE;
    }

    public static String loadProperty(final String name) {
        final String value = System.getProperty(name);
        if (StringUtils.isBlank(value)) {
            return loadEnv(name);
        }
        return value;
    }

    public static String loadEnv(final String name) {
        final String value = System.getenv(name);
        if (StringUtils.isBlank(value)) {
            return "";
        }
        return value;
    }
}
