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

import static com.microsoft.azure.vmagent.util.Constants.MILLIS_IN_SECOND;
import static hudson.init.InitMilestone.PLUGINS_STARTED;

import com.azure.core.http.rest.PagedIterable;
import com.azure.core.management.exception.ManagementError;
import com.azure.resourcemanager.AzureResourceManager;
import com.azure.resourcemanager.compute.models.OperatingSystemTypes;
import com.azure.resourcemanager.compute.models.VirtualMachine;
import com.azure.resourcemanager.resources.models.Deployment;
import com.azure.resourcemanager.resources.models.DeploymentOperation;
import com.azure.resourcemanager.resources.models.StatusMessage;
import com.cloudbees.plugins.credentials.common.StandardListBoxModel;
import com.microsoft.azure.util.AzureCredentials;
import com.microsoft.azure.util.AzureImdsCredentials;
import com.microsoft.azure.vmagent.exceptions.AzureCloudException;
import com.microsoft.azure.vmagent.remote.AzureVMAgentSSHLauncher;
import com.microsoft.azure.vmagent.resources.AzureResourceGroup;
import com.microsoft.azure.vmagent.resources.ExistingResourceGroup;
import com.microsoft.azure.vmagent.resources.NewResourceGroup;
import com.microsoft.azure.vmagent.util.AzureUtil;
import com.microsoft.azure.vmagent.util.CapacityErrors;
import com.microsoft.azure.vmagent.util.CleanUpAction;
import com.microsoft.azure.vmagent.util.Constants;
import com.microsoft.azure.vmagent.util.FailureStage;
import com.microsoft.azure.vmagent.util.PoolLock;
import com.microsoft.azure.vmagent.util.TemplateUtil;
import com.microsoft.azure.vmagent.util.XStreamDeserializable;
import com.microsoft.jenkins.credentials.AzureResourceManagerCache;
import edu.umd.cs.findbugs.annotations.CheckForNull;
import edu.umd.cs.findbugs.annotations.NonNull;
import hudson.Extension;
import hudson.Functions;
import hudson.Main;
import hudson.Util;
import hudson.init.Initializer;
import hudson.logging.LogRecorder;
import hudson.logging.LogRecorderManager;
import hudson.model.Computer;
import hudson.model.Descriptor;
import hudson.model.Failure;
import hudson.model.Label;
import hudson.model.Node;
import hudson.security.ACL;
import hudson.slaves.Cloud;
import hudson.slaves.NodeProvisioner.PlannedNode;
import hudson.slaves.SlaveComputer;
import hudson.util.ComboBoxModel;
import hudson.util.FormApply;
import hudson.util.FormValidation;
import hudson.util.ListBoxModel;
import hudson.util.StreamTaskListener;
import java.io.IOException;
import java.nio.charset.Charset;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.function.Predicate;
import java.util.concurrent.ConcurrentHashMap;
import java.util.Set;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.Callable;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.logging.Level;
import java.util.logging.Logger;
import jakarta.servlet.ServletException;
import jenkins.model.Jenkins;
import net.sf.json.JSONObject;
import org.apache.commons.lang3.StringUtils;
import org.apache.commons.lang3.math.NumberUtils;
import org.jenkinsci.plugins.cloudstats.CloudStatistics;
import org.jenkinsci.plugins.cloudstats.ProvisioningActivity;
import org.jenkinsci.plugins.cloudstats.TrackedPlannedNode;
import org.kohsuke.accmod.Restricted;
import org.kohsuke.accmod.restrictions.NoExternalUse;
import org.kohsuke.stapler.DataBoundConstructor;
import org.kohsuke.stapler.DataBoundSetter;
import org.kohsuke.stapler.HttpResponse;
import org.kohsuke.stapler.HttpResponses;
import org.kohsuke.stapler.QueryParameter;
import org.kohsuke.stapler.StaplerRequest2;
import org.kohsuke.stapler.StaplerResponse2;
import org.kohsuke.stapler.interceptor.RequirePOST;
import org.kohsuke.stapler.verb.POST;

public class AzureVMCloud extends Cloud {

    public static final Logger LOGGER = Logger.getLogger(AzureVMCloud.class.getName());

    /** Names of the stopped agents being started again, which can take minutes. */
    static final Set<String> STARTING_AGENTS = ConcurrentHashMap.newKeySet();
    /**
     * Names of the new agents being launched, until a failure is handled: their clean up action alone can't keep
     * the clean up task away, as a launcher that fails marks the agent for deletion.
     */
    static final Set<String> PROVISIONING_AGENTS = ConcurrentHashMap.newKeySet();
    private static final int DEFAULT_SSH_CONNECT_RETRY_COUNT = 3;
    private static final int SHH_CONNECT_RETRY_INTERNAL_SECONDS = 20;

    private final String credentialsId;

    private int maxVirtualMachinesLimit;

    /** The resource group of the virtual machines. */
    private AzureResourceGroup resourceGroup;

    /** Read from configurations from before the cloud kept an {@link AzureResourceGroup}, and moved to it. */
    @Deprecated
    @XStreamDeserializable
    private transient String resourceGroupReferenceType;
    @Deprecated
    @XStreamDeserializable
    private transient String newResourceGroupName;
    @Deprecated
    @XStreamDeserializable
    private transient String existingResourceGroupName;
    @Deprecated
    @XStreamDeserializable
    private transient String resourceGroupName;

    // Current set of VM templates.
    // This list should not be accessed without copying it
    // or obtaining synchronization on vmTemplatesListLock
    /** Held while the templates change, so that a template is replaced in one step. */
    private static final Object TEMPLATES_LOCK = new Object();

    private List<AzureVMAgentTemplate> vmTemplates;

    @Deprecated
    @XStreamDeserializable
    private transient List<AzureVMAgentTemplate> instTemplates;

    private int deploymentTimeout;

    private static ExecutorService threadPool;

    // True if the subscription has been verified.
    // False otherwise.
    private transient String configurationStatus;

    // Approximate virtual machine count.  Updated periodically.
    @CheckForNull
    private transient Map<String, Integer> approximateVirtualMachineCountsByTemplate;

    private transient AzureResourceManager azureClient;

    private List<AzureTagPair> cloudTags;

    private boolean disableNoDelayProvisioning;
    //The map should not be accessed without acquiring a lock of the map
    private transient Map<AzureVMAgent, AtomicInteger> agentLocks = new HashMap<>();

    /**
     * @param name the name of the cloud, generated from the credentials and resource group if empty
     * @param azureCredentialsId the Azure credentials
     * @param resourceGroup the resource group of the virtual machines, a new one named
     *                      {@value Constants#DEFAULT_RESOURCE_GROUP_NAME} if null
     */
    @DataBoundConstructor
    public AzureVMCloud(String name, String azureCredentialsId, AzureResourceGroup resourceGroup) {
        super(getOrGenerateCloudName(name, azureCredentialsId, resourceGroupOrDefault(resourceGroup).getName()));
        this.credentialsId = azureCredentialsId;
        this.resourceGroup = resourceGroupOrDefault(resourceGroup);
        this.maxVirtualMachinesLimit = Constants.DEFAULT_MAX_VM_LIMIT;
        this.deploymentTimeout = Constants.DEFAULT_DEPLOYMENT_TIMEOUT_SEC;
        this.configurationStatus = Constants.UNVERIFIED;
        setVmTemplates(Collections.emptyList());
        this.cloudTags = new ArrayList<>();
    }

    /**
     * @deprecated use {@link #AzureVMCloud(String, String, AzureResourceGroup)} and the setters
     */
    @Deprecated
    public AzureVMCloud(
            String name,
            String azureCredentialsId,
            String maxVirtualMachinesLimit,
            String deploymentTimeout,
            String resourceGroupReferenceType,
            String newResourceGroupName,
            String existingResourceGroupName,
            List<AzureVMAgentTemplate> vmTemplates) {
        this(name, azureCredentialsId,
                resourceGroup(resourceGroupReferenceType, newResourceGroupName, existingResourceGroupName));
        setMaxVirtualMachinesLimit(NumberUtils.toInt(maxVirtualMachinesLimit, Constants.DEFAULT_MAX_VM_LIMIT));
        setDeploymentTimeout(NumberUtils.toInt(deploymentTimeout, Constants.DEFAULT_DEPLOYMENT_TIMEOUT_SEC));
        setVmTemplates(vmTemplates == null ? Collections.emptyList() : vmTemplates);
    }

    private static AzureResourceGroup resourceGroupOrDefault(AzureResourceGroup resourceGroup) {
        return resourceGroup == null ? new NewResourceGroup(null) : resourceGroup;
    }

    /**
     * @return the resource group; null for a new resource group with the default name, which is what null means
     *         to the constructor, so that it is not exported
     */
    @CheckForNull
    public AzureResourceGroup getResourceGroup() {
        return resourceGroup instanceof NewResourceGroup
                && Constants.DEFAULT_RESOURCE_GROUP_NAME.equals(resourceGroup.getName()) ? null : resourceGroup;
    }

    /**
     * @return whether the plugin creates the resource group, rather than using an existing one
     */
    public boolean isNewResourceGroup() {
        return !(resourceGroup instanceof ExistingResourceGroup);
    }

    /**
     * @param referenceType         new or existing; without it, older configuration has only the name of the group it
     *                              uses
     * @param newResourceGroupName  the name of a new group
     * @param existingResourceGroupName the name of an existing group
     * @return the resource group of the older settings
     */
    private static AzureResourceGroup resourceGroup(String referenceType, String newResourceGroupName,
                                                    String existingResourceGroupName) {
        boolean existing = StringUtils.isBlank(referenceType)
                ? StringUtils.isBlank(newResourceGroupName) && StringUtils.isNotBlank(existingResourceGroupName)
                : Constants.RESOURCE_GROUP_REFERENCE_TYPE_EXISTING.equalsIgnoreCase(referenceType);
        return existing ? new ExistingResourceGroup(existingResourceGroupName)
                : new NewResourceGroup(newResourceGroupName);
    }

    @DataBoundSetter
    public void setMaxVirtualMachinesLimit(int maxVirtualMachinesLimit) {
        // 0 is no limit, a negative limit is not valid and keeps the default, as it always has
        this.maxVirtualMachinesLimit = maxVirtualMachinesLimit < 0 ? Constants.DEFAULT_MAX_VM_LIMIT
                : maxVirtualMachinesLimit;
    }

    /**
     * Timeouts under the minimum, which verification would reject so that the cloud never provisions, are raised
     * to it.
     */
    @DataBoundSetter
    public void setDeploymentTimeout(int deploymentTimeout) {
        this.deploymentTimeout = Math.max(deploymentTimeout, Constants.DEFAULT_DEPLOYMENT_TIMEOUT_SEC);
    }

    @SuppressWarnings("unused") // read resolve is called by xstream
    private Object readResolve() {
        if (resourceGroup == null) {
            // saved before the cloud kept a resource group, maybe with only the name of the group it uses
            resourceGroup = StringUtils.isAllBlank(newResourceGroupName, existingResourceGroupName)
                    && StringUtils.isNotBlank(resourceGroupName)
                    ? new NewResourceGroup(resourceGroupName)
                    : resourceGroup(resourceGroupReferenceType, newResourceGroupName, existingResourceGroupName);
        }
        configurationStatus = Constants.UNVERIFIED;
        setDeploymentTimeout(deploymentTimeout);

        if (cloudTags == null) {
            cloudTags = new ArrayList<>();
        }

        synchronized (this) {
            // Ensure that renamed field is set
            if (instTemplates != null && vmTemplates == null) {
                vmTemplates = instTemplates;
                instTemplates = null;
            }

            if (agentLocks == null) {
                agentLocks = new HashMap<>();
            }

            // Walk the list of templates and assign the parent cloud (which is transient).
            ensureVmTemplateList();
            for (AzureVMAgentTemplate template : vmTemplates) {
                template.addAzureCloudReference(this);
            }
        }

        if (vmTemplates != null) {
            // the templates of the cloud are current: only the copies kept by agents mark Ubuntu 20.04 agents
            vmTemplates.forEach(AzureVMAgentTemplate::markCurrent);
        }
        return this;
    }

    @Override
    public boolean canProvision(CloudState cloudState) {
        // Avoid logging when no template has the label, it happens a lot and is just noisy in logs.
        return getAzureAgentTemplates(cloudState.getLabel()).stream().anyMatch(this::isProvisionable);

    }

    public static synchronized ExecutorService getThreadPool() {
        if (AzureVMCloud.threadPool == null) {
            AzureVMCloud.threadPool = Executors.newCachedThreadPool();
        }
        return AzureVMCloud.threadPool;
    }

    public int getMaxVirtualMachinesLimit() {
        return maxVirtualMachinesLimit;
    }

    public int getEffectiveCloudMaxVirtualMachinesLimit() {
        return maxVirtualMachinesLimit > 0 ? maxVirtualMachinesLimit : Integer.MAX_VALUE;
    }

    public String getCloudName() {
        return this.name;
    }

    public static String getOrGenerateCloudName(String name, String credentialId, String resourceGroupName) {
        return StringUtils.isBlank(name)
                ? AzureUtil.getCloudName(credentialId, resourceGroupName)
                : name;
    }

    public String getResourceGroupName() {
        return resourceGroup.getName();
    }

    public int getDeploymentTimeout() {
        return deploymentTimeout;
    }

    public String getAzureCredentialsId() {
        return credentialsId;
    }

    /**
     * Ensures there is a valid template list available.
     */
    private void ensureVmTemplateList() {
        if (vmTemplates == null) {
            vmTemplates = new CopyOnWriteArrayList<>();
        }
    }

    /**
     * Sets the template list to a new template list.  The list is cleared and
     * the elements are iteratively added (to avoid leakage of the
     * internal template list)
     *
     * @param newTemplates Template set to use
     */
    @DataBoundSetter
    public final void setVmTemplates(List<AzureVMAgentTemplate> newTemplates) {
        for (AzureVMAgentTemplate newTemplate : newTemplates) {
            newTemplate.addAzureCloudReference(this);
        }
        synchronized (TEMPLATES_LOCK) {
            this.vmTemplates = new CopyOnWriteArrayList<>(newTemplates);
        }
    }

    public void addTemplate(AzureVMAgentTemplate template) {
        template.addAzureCloudReference(this);
        synchronized (TEMPLATES_LOCK) {
            ensureVmTemplateList();
            vmTemplates.add(template);
        }
    }

    public void removeTemplate(AzureVMAgentTemplate t) {
        synchronized (TEMPLATES_LOCK) {
            this.vmTemplates.remove(t);
        }
    }

    /**
     * Puts the templates in the order of the names given. The list of templates sends them after templates were
     * moved, and the order matters, see {@link #getAzureAgentTemplates(Label)}.
     */
    @POST
    public HttpResponse doReorderTemplates(StaplerRequest2 req) throws IOException {
        Jenkins j = Jenkins.get();
        j.checkPermission(Jenkins.ADMINISTER);
        String[] names = req.getParameterValues("template");
        if (names != null) {
            reorderTemplates(Arrays.asList(names));
            j.save();
        }
        return HttpResponses.redirectTo("templates");
    }

    /**
     * Templates not named, such as ones added since the list was shown, keep their order after the others.
     */
    void reorderTemplates(List<String> names) {
        synchronized (TEMPLATES_LOCK) {
            ensureVmTemplateList();
            List<AzureVMAgentTemplate> sorted = new ArrayList<>(vmTemplates);
            sorted.sort(Comparator.comparingInt(t -> {
                int index = names.indexOf(t.getTemplateName());
                return index < 0 ? names.size() : index;
            }));
            vmTemplates = new CopyOnWriteArrayList<>(sorted);
        }
    }

    /**
     * Replaces a template with its new settings, unless it was replaced already, such as by a save of the same
     * template at the same time, or its new name is another template's.
     *
     * @return whether it was replaced
     */
    boolean replaceTemplate(AzureVMAgentTemplate old, AzureVMAgentTemplate replacement) {
        synchronized (TEMPLATES_LOCK) {
            ensureVmTemplateList();
            List<AzureVMAgentTemplate> templates = vmTemplates;
            int index = -1;
            for (int i = 0; i < templates.size(); i++) {
                AzureVMAgentTemplate t = templates.get(i);
                if (t == old) {
                    index = i;
                } else if (replacement.getTemplateName().equals(t.getTemplateName())) {
                    return false;
                }
            }
            if (index < 0) {
                return false;
            }
            replacement.addAzureCloudReference(this);
            templates.set(index, replacement);
            return true;
        }
    }

    public List<AzureTagPair> getCloudTags() {
        return cloudTags;
    }

    @DataBoundSetter
    public void setCloudTags(List<AzureTagPair> cloudTags) {
        this.cloudTags = cloudTags;
    }

    public boolean isDisableNoDelayProvisioning() {
        return disableNoDelayProvisioning;
    }

    @DataBoundSetter
    public void setDisableNoDelayProvisioning(boolean disableNoDelayProvisioning) {
        this.disableNoDelayProvisioning = disableNoDelayProvisioning;
    }

    /**
     * Current set of templates.
     *
     * @return List of available template
     */
    public List<AzureVMAgentTemplate> getVmTemplates() {
        ensureVmTemplateList();
        return Collections.unmodifiableList(vmTemplates);
    }

    /**
     * Is the configuration set up and verified?
     *
     * @return True if the configuration set up and verified, false otherwise.
     */
    public String getConfigurationStatus() {
        return configurationStatus;
    }

    /**
     * Set the configuration verification status.
     *
     * @param status True for verified + valid, false otherwise.
     */
    public void setConfigurationStatus(String status) {
        configurationStatus = status;
    }

    /**
     * Retrieves the current approximate virtual machine count,
     * counting only VMs we've made.
     *
     * @return The approximate count
     */
    public int getApproximateVirtualMachineCount() {
        synchronized (this) {
            int count = 0;
            if (approximateVirtualMachineCountsByTemplate != null) {
                for (final Integer templateCount : approximateVirtualMachineCountsByTemplate.values()) {
                    count += templateCount;
                }
            }
            return count;
        }
    }

    /**
     * Retrieves the current count of the number of virtual machines for a specific
     * template.
     *
     * @param template the template VMs are being counted for.
     * @return The number of VMs of that template.
     */
    @Restricted(NoExternalUse.class)
    int getApproximateVirtualMachineCountForTemplate(AzureVMAgentTemplate template) {
        final String templateName = template.getTemplateName();
        synchronized (this) {
            if (approximateVirtualMachineCountsByTemplate != null) {
                final Integer templateCount = approximateVirtualMachineCountsByTemplate.get(templateName);
                if (templateCount != null) {
                    return templateCount;
                }
            }
            return 0;
        }
    }

    /**
     * Adjusts our estimate of the current number of VMs we have for a specific
     * template.
     *
     * @param delta    The change to make. Positive means we think we've got more
     *                 VMs, negative means we think we've got fewer.
     * @param template the template we're talking about.
     */
    @Restricted(NoExternalUse.class)
    void adjustApproximateVirtualMachineCount(int delta, AzureVMAgentTemplate template) {
        final String templateName = template.getTemplateName();
        synchronized (this) {
            final int currentCount = getApproximateVirtualMachineCountForTemplate(template);
            final int newCount = currentCount + delta;
            if (approximateVirtualMachineCountsByTemplate == null) {
                if (newCount != 0) {
                    setCurrentVirtualMachineCount(Collections.singletonMap(templateName, newCount));
                }
            } else {
                if (newCount == 0) {
                    approximateVirtualMachineCountsByTemplate.remove(templateName);
                    if (approximateVirtualMachineCountsByTemplate.isEmpty()) {
                        approximateVirtualMachineCountsByTemplate = null;
                    }
                } else {
                    approximateVirtualMachineCountsByTemplate.put(templateName, newCount);
                }
            }
        }
    }

    /**
     * Sets the new approximate virtual machine counts.
     * This is run by the verification task to update the VM count periodically.
     *
     * @param countsIndexedByTemplateName New approximate counts
     */
    @Restricted(NoExternalUse.class)
    void setCurrentVirtualMachineCount(Map<String, Integer> countsIndexedByTemplateName) {
        synchronized (this) {
            if (countsIndexedByTemplateName == null || countsIndexedByTemplateName.isEmpty()) {
                approximateVirtualMachineCountsByTemplate = null;
            } else {
                if (approximateVirtualMachineCountsByTemplate == null) {
                    approximateVirtualMachineCountsByTemplate = new TreeMap<>(countsIndexedByTemplateName);
                } else {
                    approximateVirtualMachineCountsByTemplate.clear();
                    approximateVirtualMachineCountsByTemplate.putAll(countsIndexedByTemplateName);
                }
            }
        }
    }

    /**
     * Returns agent template associated with the label.
     *
     * @param label Label to use for search
     * @return Agent template that has the label assigned
     */
    public AzureVMAgentTemplate getAzureAgentTemplate(Label label) {
        List<AzureVMAgentTemplate> templates = getAzureAgentTemplates(label);
        return templates.isEmpty() ? null : templates.get(0);
    }

    /**
     * When several templates have the label, agents come from the first one that can provision them, so later
     * templates act as fallbacks, for example in another region or with another VM size.
     *
     * @param label Label to use for search
     * @return the agent templates that have the label, in the configured order
     */
    public List<AzureVMAgentTemplate> getAzureAgentTemplates(Label label) {
        List<AzureVMAgentTemplate> templates = new ArrayList<>();
        for (AzureVMAgentTemplate agentTemplate : getVmTemplates()) {
            Node.Mode mode = agentTemplate.getUsageMode();
            if (mode == Node.Mode.NORMAL && (label == null || label.matches(agentTemplate.getLabelDataSet()))
                    || mode == Node.Mode.EXCLUSIVE && label != null
                    && label.matches(agentTemplate.getLabelDataSet())) {
                templates.add(agentTemplate);
            }
        }
        return templates;
    }

    /**
     * @param template a template of this cloud
     * @return whether the template can provision an agent now: it is enabled, not waiting to retry after a failed
     *     deployment, such as one for lack of capacity, and below its maximum number of virtual machines or with
     *     a stopped agent to start again
     */
    boolean isProvisionable(AzureVMAgentTemplate template) {
        if (template.isTemplateDisabled()) {
            LOGGER.log(Level.FINE, "Template {0} is disabled", template.getTemplateName());
            return false;
        }
        if (!template.retrieveTemplateProvisionStrategy().isEnabled()) {
            LOGGER.log(Level.FINE, "Template {0} is waiting to retry after a failure", template.getTemplateName());
            return false;
        }
        if (getApproximateVirtualMachineCountForTemplate(template)
                >= template.getEffectiveTemplateMaxVirtualMachinesLimit()
                && !hasReusableAgent(template, computers())) {
            LOGGER.log(Level.FINE, "Template {0} is at its maximum", template.getTemplateName());
            return false;
        }
        return true;
    }

    /**
     * @return whether one of the computers is a stopped agent that the template can start again, which does not
     *     count towards the maximum number of virtual machines because the virtual machine still exists
     */
    boolean hasReusableAgent(AzureVMAgentTemplate template, Collection<Computer> computers) {
        for (Computer computer : computers) {
            if (computer instanceof AzureVMComputer azureComputer && computer.isOffline()) {
                AzureVMAgent agent = azureComputer.getNode();
                if (agent != null && isNodeEligibleForReuse(agent, template)) {
                    return true;
                }
            }
        }
        return false;
    }

    /**
     * @return whether an agent with the name is already planned, so that templates with the same label do not
     *     start the same stopped agent twice while it is starting
     */
    static boolean isPlanned(Collection<PlannedNode> plannedNodes, String nodeName) {
        return plannedNodes.stream().anyMatch(planned -> nodeName.equals(planned.displayName));
    }

    @SuppressWarnings("unused") // called by jelly
    public AzureVMAgentTemplate getTemplate(String name) {
        return getAzureAgentTemplate(name);
    }

    /**
     * Returns agent template associated with the name.
     *
     * @param name Name to use for search
     * @return Agent template that has the name assigned
     */
    public AzureVMAgentTemplate getAzureAgentTemplate(String name) {
        return getVmTemplates().stream().filter(t -> name.equals(t.getTemplateName())).findFirst().orElse(null);
    }

    /**
     * Once a new deployment is created, construct a new AzureVMAgent object
     * given information about the template.
     *
     * @param template       Template used to create the new agent
     * @param vmName         Name of the created VM
     * @param deploymentName Name of the deployment containing the VM
     * @return New agent
     * @throws AzureCloudException If the agent cannot be created
     */
    /**
     * @return whether a resource of a deployment is a data disk of the VM, created on its own to set its performance
     *     or copy a snapshot
     */
    static boolean isDataDiskOf(String vmName, String type, String resource) {
        return "Microsoft.Compute/disks".equalsIgnoreCase(type) && resource != null
                && resource.toLowerCase(Locale.ROOT).startsWith(vmName.toLowerCase(Locale.ROOT) + "_datadisk");
    }

    public AzureVMAgent createProvisionedAgent(
            ProvisioningActivity.Id provisioningId,
            AzureVMAgentTemplate template,
            String vmName,
            String deploymentName) throws AzureCloudException {
        return createProvisionedAgent(provisioningId, template, vmName, deploymentName, null);
    }

    /**
     * @param fetchedInitScript the init script fetched from the template's URL for the deployment, null to fetch it
     */
    public AzureVMAgent createProvisionedAgent(
            ProvisioningActivity.Id provisioningId,
            AzureVMAgentTemplate template,
            String vmName,
            String deploymentName,
            @CheckForNull String fetchedInitScript) throws AzureCloudException {

        LOGGER.log(Level.INFO, "Waiting for deployment {0} with VM {1} to be completed",
                new Object[]{deploymentName, vmName});

        final int sleepTimeInSeconds = 5;
        final int timeoutInSeconds = getDeploymentTimeout();
        final int maxTries = timeoutInSeconds / sleepTimeInSeconds;
        int triesLeft = maxTries;
        do {
            triesLeft--;
            try {
                Thread.sleep(sleepTimeInSeconds * MILLIS_IN_SECOND);
            } catch (InterruptedException ex) {
                // ignore
            }

            try {
                // Create a new RM client each time because the config may expire while
                // in this long running operation
                final AzureResourceManager newAzureClient = template.retrieveAzureCloudReference().getAzureClient();

                final Deployment dep = newAzureClient.deployments()
                        .getByResourceGroup(template.getResourceGroupName(), deploymentName);
                // Might find no deployment.
                if (dep == null) {
                    throw AzureCloudException.create(
                            String.format("Could not find deployment %s", deploymentName));
                }

                PagedIterable<DeploymentOperation> ops = dep.deploymentOperations().list();
                for (DeploymentOperation op : ops) {
                    if (op.targetResource() == null) {
                        continue;
                    }
                    final String resource = op.targetResource().resourceName();
                    final String type = op.targetResource().resourceType();
                    final String state = op.provisioningState();
                    if (isDataDiskOf(vmName, type, resource) && state.equalsIgnoreCase("failed")) {
                        // a data disk created on its own failed, so the VM that would attach it won't be created
                        throw AzureCloudException.create(String.format("Deployment %s: %s:%s - %s", state, type,
                                resource, getStatusMessage(op.statusCode(), op.statusMessage())));
                    }
                    if (op.targetResource().resourceType().contains("virtualMachine")) {
                        if (resource.equalsIgnoreCase(vmName)) {

                            if (!state.equalsIgnoreCase("creating")
                                    && !state.equalsIgnoreCase("succeeded")
                                    && !state.equalsIgnoreCase("running")) {
                                final String statusCode = op.statusCode();
                                final Object statusMessage = op.statusMessage();
                                String finalStatusMessage = getStatusMessage(statusCode, statusMessage);
                                String failure = String.format("Deployment %s: %s:%s - %s",
                                        state, type, resource, finalStatusMessage);
                                String capacityErrorCode = CapacityErrors.findInStatusMessage(statusMessage);
                                throw capacityErrorCode != null
                                        ? AzureCloudException.createNoCapacity(capacityErrorCode, failure)
                                        : AzureCloudException.create(failure);
                            } else if (state.equalsIgnoreCase("succeeded")) {
                                LOGGER.log(Level.FINE, "VM available: {0}", resource);

                                final VirtualMachine vm = newAzureClient.virtualMachines()
                                        .getByResourceGroup(getResourceGroupName(), resource);
                                final OperatingSystemTypes osType = vm.storageProfile().osDisk().osType();

                                AzureVMAgent newAgent = getServiceDelegate().parseResponse(
                                        provisioningId, vmName, deploymentName, template, osType,
                                        fetchedInitScript);
                                getServiceDelegate().setVirtualMachineDetails(newAgent, template);
                                return newAgent;
                            } else {
                                LOGGER.log(Level.FINE,
                                        "Deployment {0} not yet finished ({1}): {2}:{3} - waited {4} seconds",
                                        new Object[]{deploymentName, state, type, resource,
                                                (maxTries - triesLeft) * sleepTimeInSeconds});
                            }
                        }
                    }
                }
            } catch (AzureCloudException e) {
                throw e;
            } catch (Exception e) {
                throw AzureCloudException.create(e);
            }
        } while (triesLeft > 0);

        throw AzureCloudException.create(String.format(
                "Deployment %s failed, max timeout reached (%d seconds)",
                deploymentName, timeoutInSeconds));
    }

    private static String getStatusMessage(String statusCode, Object statusMessage) {
        String finalStatusMessage = statusCode;

        if (statusMessage != null) {
            if (statusMessage instanceof StatusMessage) {
                ManagementError error = ((StatusMessage) statusMessage).error();
                finalStatusMessage += " - " + error.getMessage();
            } else {
                finalStatusMessage += " - " + statusMessage;
            }
        }
        return finalStatusMessage;
    }

    @Override
    public Collection<PlannedNode> provision(CloudState cloudState, int workLoad) {
        LOGGER.log(Level.FINE, "Starting for label {0} workLoad {1}",
                new Object[]{cloudState.getLabel(), workLoad}
        );

        if (Jenkins.get().isQuietingDown()) {
            LOGGER.log(Level.FINE, "Skipping provision as Jenkins is in quiet-down");
            return Collections.emptyList();
        }

        final List<AzureVMAgentTemplate> templates = getAzureAgentTemplates(cloudState.getLabel());
        // Verifying a template refreshes the number of virtual machines from Azure, which doesn't include the
        // deployments planned below until they complete, so every candidate is verified before any is planned
        for (AzureVMAgentTemplate template : templates) {
            if (isProvisionable(template) && !template.retrieveTemplateProvisionStrategy().isVerifiedPass()) {
                AzureVMCloudVerificationTask.verify(this.name, template.getTemplateName());
            }
        }

        // the first templates for the label that can provision now, see #canProvision
        final List<PlannedNode> plannedNodes = new ArrayList<>();
        int remaining = workLoad;
        for (AzureVMAgentTemplate template : templates) {
            if (remaining <= 0) {
                break;
            }
            if (!isProvisionable(template)) {
                continue;
            }
            int before = plannedNodes.size();
            provisionFromTemplate(template, remaining, plannedNodes);
            remaining -= (plannedNodes.size() - before) * template.getNoOfParallelJobs();
        }

        LOGGER.log(Level.INFO, "{0} planned node(s)", plannedNodes.size());
        return plannedNodes;
    }

    /**
     * Plans agents from one template, reusing stopped agents first.
     *
     * @param template     the template
     * @param workLoad     the number of executors wanted
     * @param plannedNodes where the planned agents are added
     */
    private void provisionFromTemplate(final AzureVMAgentTemplate template, int workLoad,
                                       final List<PlannedNode> plannedNodes) {
        // round up the number of required machine
        int numberOfAgents = (workLoad + template.getNoOfParallelJobs() - 1) / template.getNoOfParallelJobs();

        if (template.retrieveTemplateProvisionStrategy().isVerifiedFailed()) {
            LOGGER.log(Level.INFO, "Template {0} has just verified failed", template.getTemplateName());
            if (StringUtils.isNotBlank(template.getTemplateStatusDetails())) {
                LOGGER.log(Level.INFO, template.getTemplateStatusDetails());
            }
            return;
        }

        numberOfAgents = reuseStoppedAgents(template, numberOfAgents, plannedNodes);

        // provision new nodes if required
        if (numberOfAgents > 0) {
            if (template.getMaximumDeploymentSize() > 0 && numberOfAgents > template.getMaximumDeploymentSize()) {
                LOGGER.log(Level.FINE,
                        "Reduced template {0} deployment from {1} to {2} nodes, due to its maximumDeploymentSize",
                        new Object[]{template.getTemplateName(), numberOfAgents,
                                template.getMaximumDeploymentSize()});
                numberOfAgents = template.getMaximumDeploymentSize();
            }

            try {
                // Determine how many agents we can actually provision from here and
                // adjust our count (before deployment to avoid races)
                final int adjustedNumberOfAgents;
                synchronized (this) {
                    adjustedNumberOfAgents = calculateNumberOfAgentsToRequest(template, numberOfAgents);
                    adjustApproximateVirtualMachineCount(adjustedNumberOfAgents, template);
                }
                if (adjustedNumberOfAgents == 0) {
                    return;
                }
                doProvision(adjustedNumberOfAgents, plannedNodes, template);
                // wait for deployment completion and then check for created nodes
            } catch (Exception e) {
                LOGGER.log(
                        Level.SEVERE,
                        String.format("Failure provisioning agents about '%s'", template.getLabels()),
                        e);
            }
        }
    }

    /**
     * Starts agents of the template that were stopped when idle, instead of creating new ones.
     *
     * @param template       the template
     * @param numberOfAgents how many agents are wanted
     * @param plannedNodes   where the started agents are added; they are added to Jenkins when started
     * @return how many agents are still wanted
     */
    int reuseStoppedAgents(final AzureVMAgentTemplate template, int numberOfAgents,
                           final List<PlannedNode> plannedNodes) {
        return reuseStoppedAgents(template, numberOfAgents, plannedNodes, agent -> true);
    }

    /**
     * Starts agents of the template that were stopped when idle, instead of creating new ones.
     *
     * @param template       the template
     * @param numberOfAgents how many agents are wanted
     * @param plannedNodes   where the started agents are added; they are added to Jenkins when started
     * @param filter         which of the stopped agents with the labels of the template may be started
     * @return how many agents are still wanted
     */
    int reuseStoppedAgents(final AzureVMAgentTemplate template, int numberOfAgents,
                           final List<PlannedNode> plannedNodes, Predicate<AzureVMAgent> filter) {
        // reuse existing nodes if available
        LOGGER.log(Level.FINE, "Checking for node reuse options");
        for (Computer agentComputer : computers()) {
            if (numberOfAgents == 0) {
                break;
            }
            if (agentComputer instanceof AzureVMComputer azureComputer && agentComputer.isOffline()) {
                final AzureVMAgent agentNode = azureComputer.getNode();
                // an agent a user took offline is kept offline; claiming the agent before looking for its VM
                // keeps two provisioning runs from both counting it
                if (agentNode != null && !azureComputer.isSetOfflineByUser()
                        && isNodeEligibleForReuse(agentNode, template) && filter.test(agentNode)
                        && !isPlanned(plannedNodes, agentNode.getNodeName())
                        && STARTING_AGENTS.add(agentNode.getNodeName())) {
                    LOGGER.log(Level.FINE, "Agent computer eligible for reuse {0}", agentComputer.getName());

                    boolean submitted = false;
                    try {
                        if (AzureVMManagementServiceDelegate.virtualMachineExists(agentNode)) {
                            plannedNodes.add(new PlannedNode(agentNode.getNodeName(),
                                    Computer.threadPoolForRemoting.submit(() -> {
                                        final Object agentLock = getLockForAgent(agentNode);
                                        try {
                                            synchronized (agentLock) {
                                                SlaveComputer computer = agentNode.getComputer();

                                                if (computer != null && computer.isOnline()) {
                                                    return agentNode;
                                                }
                                                LOGGER.log(Level.INFO, "Found existing node, starting VM {0}",
                                                        agentNode.getNodeName());

                                                try {
                                                    // kept from clean up while the VM starts, as before a restart;
                                                    // not reusable from here on, and saved so, so that if Jenkins
                                                    // restarts while the VM starts, the VM is stopped again; under
                                                    // the agent's lock, so after a shut down already under way
                                                    synchronized (agentNode) {
                                                        agentNode.blockCleanUpAction();
                                                        agentNode.setEligibleForReuse(false);
                                                    }
                                                    getServiceDelegate().startVirtualMachine(agentNode);
                                                    // set virtual machine details again
                                                    getServiceDelegate().setVirtualMachineDetails(
                                                            agentNode, template);
                                                    Jenkins.get().addNode(agentNode);
                                                    azureComputer.setTemporaryOfflineCause(null);
                                                    if (agentNode.getAgentLaunchMethod().equalsIgnoreCase("SSH")) {
                                                        retrySshConnect(azureComputer);
                                                    } else { // Wait until node is online
                                                        waitUntilJNLPNodeIsOnline(agentNode);
                                                    }
                                                    LOGGER.info(String.format("Remove suspended status for node: %s",
                                                            agentNode.getNodeName()));
                                                    azureComputer.setAcceptingTasks(true);
                                                    agentNode.clearCleanUpAction();
                                                } catch (Exception e) {
                                                    // not started again, so that a new agent replaces it
                                                    azureComputer.setAcceptingTasks(false);
                                                    agentNode.setEligibleForReuse(false);
                                                    agentNode.setCleanUpAction(CleanUpAction.DELETE,
                                                            Messages._Shutdown_Agent_Failed_To_Revive());
                                                    throw AzureCloudException.create(e);
                                                }
                                                template.retrieveTemplateProvisionStrategy().success();
                                                return agentNode;
                                            }
                                        } finally {
                                            releaseLockForAgent(agentNode);
                                            STARTING_AGENTS.remove(agentNode.getNodeName());
                                        }
                                    }), template.getNoOfParallelJobs()));
                            submitted = true;
                            numberOfAgents--;
                        }
                    } catch (Exception e) {
                        // Couldn't bring the node back online.  Mark it as needing deletion
                        LOGGER.log(Level.WARNING, String.format("Failed to reuse agent computer %s",
                                agentComputer.getName()), e);
                        azureComputer.setAcceptingTasks(false);
                        agentNode.setCleanUpAction(CleanUpAction.DELETE,
                                Messages._Shutdown_Agent_Failed_To_Revive());
                    } finally {
                        if (!submitted) {
                            STARTING_AGENTS.remove(agentNode.getNodeName());
                        }
                    }
                }
            }
        }
        return numberOfAgents;
    }

    /**
     * @return the computers of Jenkins, among which are the stopped agents that can be started again
     */
    Collection<Computer> computers() {
        return Arrays.asList(Jenkins.get().getComputers());
    }

    /**
     * Works out how many VMs our limits allow us to request.
     *
     * @param template              The template in question
     * @param desiredNumberOfAgents The number of VMs we'd like to have if there
     *                              were no limits.
     * @return The number we can request before exceeding our cloud and template
     * limits.
     */
    @Restricted(NoExternalUse.class)
    // Package access for tests only
    int calculateNumberOfAgentsToRequest(final AzureVMAgentTemplate template, int desiredNumberOfAgents) {
        final int currentVMsForTemplate = Math.max(0, getApproximateVirtualMachineCountForTemplate(template));
        final int maxVMsForTemplate = template.getEffectiveTemplateMaxVirtualMachinesLimit();
        final int currentVMsForCloud = Math.max(0, getApproximateVirtualMachineCount());
        final int maxVMsForCloud = getEffectiveCloudMaxVirtualMachinesLimit();
        final int maxBeforeTemplateLimit = Math.max(0, maxVMsForTemplate - currentVMsForTemplate);
        final int maxBeforeCloudLimit = Math.max(0, maxVMsForCloud - currentVMsForCloud);
        final int adjustedNumberOfAgents = Math.min(Math.min(maxBeforeTemplateLimit, maxBeforeCloudLimit),
                desiredNumberOfAgents);
        final String templateMsg = desiredNumberOfAgents > maxBeforeTemplateLimit
                ? ", have template limit of {3} but have {4} VMs already so we can have {5} more"
                : ", currently have {4} VMs of this template";
        final String cloudMsg = desiredNumberOfAgents > maxBeforeCloudLimit
                ? ", have cloud limit of {6} but have {7} VMs already so we can only have {8} more"
                : ", currently have {7} VMs in cloud";
        final Object[] logParams = new Object[]{template.getTemplateName(), desiredNumberOfAgents,
                adjustedNumberOfAgents, maxVMsForTemplate, currentVMsForTemplate, maxBeforeTemplateLimit,
                maxVMsForCloud, currentVMsForCloud, maxBeforeCloudLimit};
        if (adjustedNumberOfAgents == 0) {
            LOGGER.log(Level.INFO, "Wanted to create {1} nodes from template {0} but cannot create any"
                    + templateMsg + cloudMsg, logParams);
        } else if (adjustedNumberOfAgents < desiredNumberOfAgents) {
            LOGGER.log(Level.INFO, "Wanted to create {1} nodes from template {0} but can only create {2}"
                    + templateMsg + cloudMsg, logParams);
        } else {
            LOGGER.log(Level.INFO, "Creating {1} nodes from template {0}" + templateMsg + cloudMsg, logParams);
        }
        return adjustedNumberOfAgents;
    }

    public void doProvision(final int numberOfNewAgents,
                            List<PlannedNode> plannedNodes,
                            final AzureVMAgentTemplate template) {
        doProvision(numberOfNewAgents, plannedNodes, template, false);
    }

    public void doProvision(
            final int numberOfNewAgents,
            List<PlannedNode> plannedNodes,
            final AzureVMAgentTemplate template,
            final boolean isProvisionOutside) {
        if (template.getScaleSet() != null) {
            new ScaleSetProvisioner(this, template).provision(numberOfNewAgents, plannedNodes, isProvisionOutside);
        } else {
            provisionDeployment(numberOfNewAgents, plannedNodes, template, isProvisionOutside);
        }
    }

    /**
     * Deploys virtual machines for new agents of a template that describes the virtual machines.
     */
    private void provisionDeployment(
            final int numberOfNewAgents,
            List<PlannedNode> plannedNodes,
            final AzureVMAgentTemplate template,
            final boolean isProvisionOutside) {
        Callable<AzureVMDeploymentInfo> callableTask = new Callable<AzureVMDeploymentInfo>() {
            @Override
            public AzureVMDeploymentInfo call() throws AzureCloudException {
                try {
                    return template.provisionAgents(
                            new StreamTaskListener(System.out, Charset.defaultCharset()), numberOfNewAgents);
                } catch (AzureCloudException e) {
                    throw e;
                } catch (Exception e) {
                    throw AzureCloudException.create(e);
                }
            }
        };

        final Future<AzureVMDeploymentInfo> deploymentFuture = getThreadPool().submit(callableTask);

        for (int i = 0; i < numberOfNewAgents; i++) {
            final int index = i;
            final ProvisioningActivity.Id provisioningId =
                    new ProvisioningActivity.Id(this.name, template.getTemplateName());

            plannedNodes.add(new TrackedPlannedNode(
                    provisioningId,
                    template.getNoOfParallelJobs(),
                    Computer.threadPoolForRemoting.submit(new Callable<Node>() {
                        @Override
                        public Node call() throws AzureCloudException {
                            // Wait for the future to complete
                            try {
                                PoolLock.provisionLock(template); //Only lock for pool maintaining.
                                if (isProvisionOutside) {
                                    CloudStatistics.ProvisioningListener.get().onStarted(provisioningId);
                                }
                                AzureVMDeploymentInfo info;
                                try {
                                    info = deploymentFuture.get();
                                } catch (InterruptedException | ExecutionException e) {
                                    handleProvisioningFailure(template, null, e, FailureStage.DEPLOYMENT);
                                    throw AzureCloudException.create(e);
                                }

                                final String deploymentName = info.getDeploymentName();
                                final String vmBaseName = info.getVmBaseName();
                                final String vmName = String.format("%s%d", vmBaseName, index);

                                AzureVMAgent agent;
                                try {
                                    agent = createProvisionedAgent(
                                            provisioningId,
                                            template,
                                            vmName,
                                            deploymentName,
                                            info.getFetchedInitScript());
                                } catch (AzureCloudException e) {
                                    LOGGER.log(
                                            Level.SEVERE,
                                            String.format("Failure creating provisioned agent '%s'", vmName),
                                            e);

                                    handleProvisioningFailure(template, vmName, e, FailureStage.PROVISIONING);
                                    throw e;
                                }

                                // the SSH launcher reports some of its failures to the template itself
                                boolean launchFailureReported = false;
                                PROVISIONING_AGENTS.add(agent.getNodeName());
                                try {
                                    LOGGER.log(Level.FINE, "Adding agent {0} to Jenkins nodes",
                                            agent.getNodeName());
                                    // Place the node in blocked state while it starts, and while a failure is
                                    // handled, so that the clean up task leaves a VM that is kept
                                    agent.blockCleanUpAction();
                                    Jenkins.get().addNode(agent);
                                    Computer computer = agent.toComputer();
                                    if (agent.getAgentLaunchMethod().equalsIgnoreCase("SSH")
                                            && computer != null) {
                                        computer.connect(false).get();
                                        // the launcher returns normally when it fails to connect or initialize
                                        if (computer.isOffline()) {
                                            launchFailureReported = agent.isLaunchFailureReported();
                                            throw AzureCloudException.create("Agent " + agent.getNodeName()
                                                    + " could not be launched over SSH");
                                        }
                                    } else if (agent.getAgentLaunchMethod()
                                            .equalsIgnoreCase("JNLP")) {
                                        // Wait until node is online
                                        waitUntilJNLPNodeIsOnline(agent);
                                    }
                                    // Place node in default state, now can be
                                    // dealt with by the cleanup task.
                                    agent.clearCleanUpAction();
                                } catch (Exception e) {
                                    // the launcher marks a failed agent for deletion
                                    agent.blockCleanUpAction();
                                    LOGGER.log(
                                            Level.SEVERE,
                                            String.format("Failure to in post-provisioning for '%s'", vmName),
                                            e);

                                    handleProvisioningFailure(template, vmName, e, FailureStage.POSTPROVISIONING,
                                            !launchFailureReported);

                                    // Remove the node from jenkins
                                    try {
                                        Jenkins.get().removeNode(agent);
                                    } catch (IOException nodeRemoveEx) {
                                        LOGGER.log(
                                                Level.SEVERE,
                                                String.format("Failure removing Jenkins node for '%s'", vmName),
                                                nodeRemoveEx);
                                        // Do not throw to avoid it being recorded
                                        // left to the clean up task, unless its VM is kept
                                        if (!template.isKeepFailedDeployments()) {
                                            agent.setCleanUpAction(CleanUpAction.DELETE,
                                                    Messages._Agent_Failed_To_Connect());
                                        }
                                    }
                                    throw AzureCloudException.create(e);
                                } finally {
                                    PROVISIONING_AGENTS.remove(agent.getNodeName());
                                }
                                if (isProvisionOutside) {
                                    CloudStatistics.ProvisioningListener.get().onComplete(provisioningId, agent);
                                }
                                template.retrieveTemplateProvisionStrategy().success();
                                return agent;
                            } catch (AzureCloudException e) {
                                if (isProvisionOutside) {
                                    CloudStatistics.ProvisioningListener.get().onFailure(provisioningId, e);
                                }
                                throw e;
                            } finally {
                                PoolLock.provisionUnlock(template);
                            }
                        }
                    })));
        }
    }

    /**
     * Cleans up after an agent failed to provision: deletes its VM, unless the template keeps the VMs of failed
     * deployments, and marks the template as failing.
     *
     * @param vmName the VM that was created, null if none was
     */
    void handleProvisioningFailure(AzureVMAgentTemplate template, @CheckForNull String vmName, Exception e,
                                   FailureStage stage) {
        handleProvisioningFailure(template, vmName, e, stage, true);
    }

    /**
     * @param recordFailure whether to mark the template as failing, which is already done when the failure was
     *                      reported to it
     */
    void handleProvisioningFailure(AzureVMAgentTemplate template, @CheckForNull String vmName, Exception e,
                                   FailureStage stage, boolean recordFailure) {
        // a deployment can fail before it creates the VM, and then there is nothing to keep
        if (vmName != null && template.isKeepFailedDeployments() && !mayExist(vmName, template)) {
            vmName = null;
        }
        // Attempt to terminate whatever was created if any
        if (vmName != null && template.isKeepFailedDeployments()) {
            LOGGER.log(Level.WARNING, "Keeping failed VM {0}, delete it once done", vmName);
        } else if (vmName != null) {
            try {
                getServiceDelegate().terminateVirtualMachine(vmName, template);
            } catch (AzureCloudException terminateEx) {
                LOGGER.log(Level.SEVERE, String.format("Failure terminating previous failed agent '%s'", vmName),
                        terminateEx);
                // Do not throw to avoid it being recorded
            }
        }
        // a kept VM still exists, and counts towards the limits until it is deleted
        if (vmName == null || !template.isKeepFailedDeployments()) {
            template.retrieveAzureCloudReference().adjustApproximateVirtualMachineCount(-1, template);
        }
        // Update the template status given this new issue.
        // lack of capacity only holds the template back for a while, so the next one with the label is tried
        if (recordFailure) {
            CapacityErrors.recordFailure(template, e, stage);
        }
    }

    /**
     * @return whether the VM exists, or may: one Azure could not be asked about is taken to exist, so that it
     *     stays counted
     */
    private boolean mayExist(String vmName, AzureVMAgentTemplate template) {
        try {
            return getServiceDelegate().virtualMachineExists(vmName, template.getResourceGroupName());
        } catch (AzureCloudException | RuntimeException e) {
            LOGGER.log(Level.WARNING, "Could not check whether failed VM " + vmName + " exists", e);
            return true;
        }
    }

    private void retrySshConnect(final AzureVMComputer azureComputer) throws ExecutionException, InterruptedException {
        int count = 0;
        while (true) {
            try {
                azureComputer.connect(false).get();
                return;
            } catch (InterruptedException | ExecutionException e) {
                if (count >= DEFAULT_SSH_CONNECT_RETRY_COUNT) {
                    throw e;
                }
                LOGGER.warning(String.format("Fail to connect %s with SSH for %s", azureComputer.getName(),
                        e.getMessage()));
                count++;
                TimeUnit.SECONDS.sleep(SHH_CONNECT_RETRY_INTERNAL_SECONDS);
            }
        }
    }

    /**
     * Wait till a node that connects through JNLP comes online and connects to
     * Jenkins.
     *
     * @param agent Node to wait for
     * @throws AzureCloudException If the wait time expires or other exception happens
     */
    void waitUntilJNLPNodeIsOnline(final AzureVMAgent agent) throws AzureCloudException {
        LOGGER.log(Level.INFO, "Azure Cloud: waitUntilOnline: for agent {0}", agent.getDisplayName());
        Callable<String> callableTask = new Callable<String>() {

            @Override
            public String call() {
                try {
                    Computer computer = agent.toComputer();
                    if (computer != null) {
                        computer.waitUntilOnline();
                    }
                } catch (InterruptedException e) {
                    // just ignore
                }
                return "success";
            }
        };
        Future<String> future = getThreadPool().submit(callableTask);

        try {
            // 30 minutes is decent time for the node to be alive
            final int timeoutInMinutes = 30;
            String result = future.get(timeoutInMinutes, TimeUnit.MINUTES);
            LOGGER.log(Level.INFO, "Azure Cloud: waitUntilOnline: node {0} is alive, result {1}",
                    new Object[]{agent.getDisplayName(), result});
        } catch (Exception ex) {
            throw AzureCloudException.create(String.format("Azure Cloud: waitUntilOnline: "
                    + "Failure waiting {0} till online", agent.getDisplayName()), ex);
        } finally {
            future.cancel(true);
        }
    }

    /**
     * Checks if node configuration matches with template definition.
     */
    private boolean isNodeEligibleForReuse(AzureVMAgent agentNode, AzureVMAgentTemplate agentTemplate) {
        if (!agentNode.isEligibleForReuse()) {
            return false;
        }
        if (!TemplateUtil.canStartAgainFor(agentNode.getTemplate(), agentTemplate)) {
            return false;
        }
        // the agents of a template Azure has no capacity for are held back with it, also from the templates with the
        // same labels that it falls back to, in any cloud: the template is the one of the agent's own cloud
        String templateName = agentNode.getTemplate() == null ? null : agentNode.getTemplate().getTemplateName();
        AzureVMCloud owner = agentNode.getCloud();
        AzureVMAgentTemplate deployedFrom = templateName == null || owner == null ? null
                : owner.getAzureAgentTemplate(templateName);
        if (deployedFrom != null && deployedFrom.retrieveTemplateProvisionStrategy().isNoCapacity()) {
            return false;
        }

        // Check for null label and mode.
        if (StringUtils.isBlank(agentNode.getLabelString()) && (agentNode.getMode() == Node.Mode.NORMAL)) {
            return true;
        }

        if (StringUtils.isNotBlank(agentNode.getLabelString()) && agentNode.getLabelString().equalsIgnoreCase(
                agentTemplate.getLabels())) {
            return true;
        }

        return false;
    }

    /**
     * @param agent an agent
     * @return whether the stopped agent is being started again
     */
    static boolean isStarting(AzureVMAgent agent) {
        return STARTING_AGENTS.contains(agent.getNodeName());
    }

    /**
     * @param agent an agent
     * @return whether the new agent is being launched, or its failure to launch handled
     */
    static boolean isProvisioning(AzureVMAgent agent) {
        String name = agent.getNodeName();
        return name != null && PROVISIONING_AGENTS.contains(name);
    }

    private Object getLockForAgent(AzureVMAgent agent) {
        synchronized (agentLocks) {
            AtomicInteger lockCount = agentLocks.computeIfAbsent(agent, (a) -> new AtomicInteger(0));
            lockCount.incrementAndGet();
            return lockCount;
        }
    }

    private void releaseLockForAgent(AzureVMAgent agent) {
        synchronized (agentLocks) {
            AtomicInteger lockCount = agentLocks.get(agent);
            if (lockCount != null && lockCount.decrementAndGet() == 0) {
                agentLocks.remove(agent);
            }
        }
    }

    public AzureResourceManager getAzureClient() {
        if (azureClient == null && credentialsId != null) {
            this.azureClient = AzureResourceManagerCache.get(credentialsId);
        }

        return azureClient;
    }

    public AzureVMManagementServiceDelegate getServiceDelegate() {
        return AzureVMManagementServiceDelegate.getInstance(getAzureClient(), credentialsId);
    }

    @Restricted(NoExternalUse.class) // jelly
    public AzureVMAgentTemplate.DescriptorImpl getTemplateDescriptor() {
        return (AzureVMAgentTemplate.DescriptorImpl) Jenkins.get().getDescriptorOrDie(AzureVMAgentTemplate.class);
    }

    boolean templateNameExists(String templateName) {
        return vmTemplates.stream()
                .anyMatch(template -> templateName.equals(template.getTemplateName()));
    }

    public String checkName(String name) throws Failure {
        if (name == null) {
            throw new Failure("Query parameter 'name' is required");
        }

        final String trimmedName = name.trim();
        Jenkins.checkGoodName(trimmedName);

        if (templateNameExists(name)) {
            throw new Failure(Messages.templateAlreadyExists(name));
        }

        // looks good
        return trimmedName;
    }

    @POST
    public synchronized void doCreate(
            StaplerRequest2 req,
            StaplerResponse2 rsp,
            @QueryParameter String name,
            @QueryParameter String mode,
            @QueryParameter String from
    )
            throws IOException, ServletException {
        Jenkins j = Jenkins.get();
        j.checkPermission(Jenkins.ADMINISTER);

        // the dialog on the templates page copies when a template is chosen, the old page when its box is ticked
        if ("on".equals(mode) || Util.fixEmpty(from) != null) {
            name = checkName(name);

            if (Util.fixEmpty(from) == null) {
                throw new Failure(Messages.specifyTemplateToCopyFrom());
            }

            AzureVMAgentTemplate src = getVmTemplates()
                    .stream()
                    .filter(template -> template.getTemplateName().equals(from))
                    .findFirst()
                    .orElseThrow(() -> new Failure(Messages.templateNotFound(from)));

            // copy through XStream
            String xml = Jenkins.XSTREAM.toXML(src);
            // Not great, but template name is final
            xml = xml.replace(
                    "<templateName>"
                            + src.getTemplateName()
                            + "</templateName>",
                    "<templateName>" + name + "</templateName>"
            );
            AzureVMAgentTemplate result = (AzureVMAgentTemplate) Jenkins.XSTREAM.fromXML(xml);
            addTemplate(result);
            // send the browser to the config page
            rsp.sendRedirect2(Functions.getNearestAncestorUrl(req, this) + "/" + result.getUrl());
        } else {
            handleNewVmAgentTemplatePage(name, req, rsp);
        }
    }


    @POST
    public HttpResponse doDoCreate(StaplerRequest2 req) throws Descriptor.FormException, IOException, ServletException {
        Jenkins j = Jenkins.get();
        j.checkPermission(Jenkins.ADMINISTER);
        AzureVMAgentTemplate newTemplate =
                getTemplateDescriptor().newInstance(req, applyEnabledToggle(req.getSubmittedForm()));

        if (StringUtils.isBlank(newTemplate.getTemplateName())) {
            throw new Descriptor.FormException("Template name is mandatory", "templateName");
        }

        boolean templateNameExists = templateNameExists(newTemplate.getTemplateName());
        if (templateNameExists) {
            throw new Descriptor.FormException("Agent template name must be unique", "templateName");
        }
        AzureVMAgentTemplate.verifyAgentService(newTemplate);

        addTemplate(newTemplate);
        j.save();
        // take the user back.
        return FormApply.success("templates");
    }


    /**
     * Turns the enable / disable toggle in the app bar of the template pages into the template's setting.
     *
     * @param form the submitted template form
     * @return the form
     */
    static JSONObject applyEnabledToggle(JSONObject form) {
        if (form.has("templateEnabled")) {
            form.put("templateDisabled", !form.getBoolean("templateEnabled"));
            form.remove("templateEnabled");
        }
        return form;
    }

    private void handleNewVmAgentTemplatePage(
            String name,
            StaplerRequest2 req,
            StaplerResponse2 rsp) throws IOException, ServletException {
        checkName(name);
        // the dialog on the templates page posts its fields, not a structured form
        JSONObject formData = new JSONObject();
        formData.put("templateName", name);
        req.setAttribute("instance", formData);
        req.getView(this, "_new.jelly").forward(req, rsp);
    }

    @Override
    public Cloud reconfigure(@NonNull StaplerRequest2 req, JSONObject form) throws Descriptor.FormException {
        // cloud configuration doesn't contain templates anymore, so just keep existing ones.
        var newInstance = (AzureVMCloud) super.reconfigure(req, form);
        newInstance.setVmTemplates(this.vmTemplates);
        return newInstance;
    }

    @Extension
    public static class DescriptorImpl extends Descriptor<Cloud> {

        private static final String LOG_RECORDER_NAME = "Azure VM Agent (Auto)";

        public String getLogRecorderName() {
            return LOG_RECORDER_NAME;
        }

        @Initializer(before = PLUGINS_STARTED)
        public static void addAliases() {
            Jenkins.XSTREAM2.addCompatibilityAlias(
                    "com.microsoft.azure.AzureVMCloud", AzureVMCloud.class);
            Jenkins.XSTREAM2.addCompatibilityAlias(
                    "com.microsoft.azure.AzureVMAgent", AzureVMAgent.class);
            Jenkins.XSTREAM2.addCompatibilityAlias(
                    "com.microsoft.azure.remote.AzureVMAgentSSHLauncher", AzureVMAgentSSHLauncher.class);
            Jenkins.XSTREAM2.addCompatibilityAlias(
                    "com.microsoft.azure.AzureVMAgentTemplate", AzureVMAgentTemplate.class);
            Jenkins.XSTREAM2.addCompatibilityAlias(
                    "com.microsoft.azure.AzureVMCloudRetensionStrategy", AzureVMCloudRetensionStrategy.class);
            Jenkins.XSTREAM2.addCompatibilityAlias(
                    "com.microsoft.azure.AzureVMAgentPostBuildAction", AzureVMAgentPostBuildAction.class);
            Jenkins.XSTREAM2.addCompatibilityAlias(
                    "com.microsoft.azure.Messages", Messages.class);
        }

        @Initializer(before = PLUGINS_STARTED)
        public static void addLogRecorder(Jenkins h) throws IOException {
            if (Main.isUnitTest) {
                // TODO once https://github.com/jenkinsci/jenkins/pull/10612 is in baseline then this can be removed
                // Tests are randomly failing due to it and timing changes in JUnit 5 upgrade
                return;
            }

            // avoid the failure in dynamic loading.
            if (!h.hasPermission(Jenkins.ADMINISTER)) {
                return;
            }
            LogRecorderManager manager = h.getLog();
            LogRecorder recorder = new LogRecorder(LOG_RECORDER_NAME);
            List<LogRecorder> logRecorders = manager.getRecorders();
            if (!logRecorders.contains(recorder)) {
                String packageName = AzureVMAgent.class.getPackage().getName();
                recorder.getLoggers().add(new LogRecorder.Target(packageName, Level.WARNING));
                logRecorders.add(recorder);
                recorder.save();
            }
        }

        @POST
        public ComboBoxModel doFillCopyNewTemplateFromItems(@QueryParameter String cloudName) {
            ComboBoxModel model = new ComboBoxModel();
            Jenkins.get().checkPermission(Jenkins.ADMINISTER);
            AzureVMCloud cloud = getAzureCloud(cloudName);
            if (cloud != null) {
                for (AzureVMAgentTemplate template : cloud.getVmTemplates()) {
                    model.add(template.getTemplateName());
                }
            }
            return model;
        }

        private AzureVMCloud getAzureCloud(String cloudName) {
            Cloud cloud = Jenkins.get().getCloud(cloudName);

            if (cloud instanceof AzureVMCloud) {
                return (AzureVMCloud) cloud;
            }

            return null;
        }

        @Override
        @NonNull
        public String getDisplayName() {
            return Constants.AZURE_CLOUD_DISPLAY_NAME;
        }

        public String getDefaultserviceManagementURL() {
            return Constants.DEFAULT_MANAGEMENT_URL;
        }

        public int getDefaultMaxVMLimit() {
            return Constants.DEFAULT_MAX_VM_LIMIT;
        }

        public int getDefaultDeploymentTimeout() {
            return Constants.DEFAULT_DEPLOYMENT_TIMEOUT_SEC;
        }

        public String getDefaultResourceGroupName() {
            return Constants.DEFAULT_RESOURCE_GROUP_NAME;
        }

        public AzureResourceGroup getDefaultResourceGroup() {
            return new NewResourceGroup(null);
        }

        /**
         * @return the deployment timeout as submitted, as binding the cloud turns one that is not valid into the
         *     default; the default when it is left empty
         */
        static String submittedDeploymentTimeout(JSONObject form) {
            String timeout = Util.fixEmptyAndTrim(form.optString("deploymentTimeout"));
            return timeout == null ? String.valueOf(Constants.DEFAULT_DEPLOYMENT_TIMEOUT_SEC) : timeout;
        }

        /**
         * Verifies the cloud as it is in the form, posted as when saving it.
         */
        @RequirePOST
        public FormValidation doVerifyConfiguration(StaplerRequest2 req) throws ServletException {
            Jenkins.get().checkPermission(Jenkins.ADMINISTER);
            JSONObject form = req.getSubmittedForm();
            AzureVMCloud cloud;
            try {
                cloud = req.bindJSON(AzureVMCloud.class, form);
            } catch (RuntimeException e) {
                return FormValidation.error(e, "The cloud is not valid");
            }
            try {
                AzureResourceManager azureClient = AzureResourceManagerCache.get(cloud.getAzureCredentialsId());
                if (azureClient == null) {
                    return FormValidation.error("Cannot get Azure client");
                }

                final String validationResult = AzureVMManagementServiceDelegate
                        .getInstance(azureClient, cloud.getAzureCredentialsId())
                        .getVerifier().verifyConfiguration(cloud.getResourceGroupName(),
                                cloud.getResourceGroup() instanceof ExistingResourceGroup,
                                submittedDeploymentTimeout(form));
                if (!validationResult.equalsIgnoreCase(Constants.OP_SUCCESS)) {
                    return FormValidation.error(validationResult);
                }
                return FormValidation.ok(Messages.Azure_Config_Success());
            } catch (Exception e) {
                return FormValidation.error(e, "Failed to verify configuration");
            }
        }

        @POST
        public FormValidation doCheckDeploymentTimeout(@QueryParameter String value) {
            if (!Jenkins.get().hasPermission(Jenkins.ADMINISTER) || Util.fixEmptyAndTrim(value) == null
                    || AzureUtil.isValidTimeOut(value.trim())) {
                return FormValidation.ok();
            }
            return FormValidation.error(Messages.Azure_GC_Template_Deployment_Timeout_Err());
        }

        @POST
        public ListBoxModel doFillAzureCredentialsIdItems(@QueryParameter String azureCredentialsId) {
            StandardListBoxModel model = new StandardListBoxModel();
            Jenkins context = Jenkins.get();
            if (!context.hasPermission(Jenkins.ADMINISTER)) {
                return model.includeCurrentValue(azureCredentialsId);
            }
            return model
                    .includeAs(ACL.SYSTEM, context, AzureCredentials.class)
                    .includeAs(ACL.SYSTEM, context, AzureImdsCredentials.class);
        }
    }
}
