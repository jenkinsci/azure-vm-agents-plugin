package com.microsoft.azure.vmagent;

import com.azure.core.management.exception.ManagementException;
import com.microsoft.azure.vmagent.exceptions.AzureCloudException;
import com.microsoft.azure.vmagent.launcher.AzureSSHLauncher;
import com.microsoft.azure.vmagent.scaleset.ScaleSetInstance;
import com.microsoft.azure.vmagent.scaleset.ScaleSetInstanceRegistry;
import com.microsoft.azure.vmagent.scaleset.ScaleSetService;
import com.microsoft.azure.vmagent.scaleset.UniformScaleSet;
import com.microsoft.azure.vmagent.util.AzureUtil;
import com.microsoft.azure.vmagent.util.CleanUpAction;
import com.microsoft.azure.vmagent.util.Constants;
import com.microsoft.azure.vmagent.util.InitScriptFetcher;
import edu.umd.cs.findbugs.annotations.CheckForNull;
import hudson.Util;
import hudson.model.Descriptor;
import hudson.model.Node;
import hudson.util.FormValidation;
import java.io.IOException;
import java.net.HttpURLConnection;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.TimeUnit;
import java.util.logging.Level;
import java.util.logging.Logger;
import jenkins.model.JenkinsLocationConfiguration;
import org.jenkinsci.plugins.cloudstats.ProvisioningActivity;

/**
 * Agents on the instances of an existing Uniform scale set.
 */
final class ScaleSetAgents {

    private static final Logger LOGGER = Logger.getLogger(ScaleSetAgents.class.getName());

    /**
     * How long an instance the plugin added may have no agent before it is deleted: its agent is added to Jenkins
     * moments after the scale out that added it.
     */
    static final long ORPHAN_GRACE_MILLIS = TimeUnit.HOURS.toMillis(1);

    private ScaleSetAgents() {
    }

    /**
     * @return whether the template's agents are launched over SSH, rather than connecting to Jenkins themselves; a
     *     built-in image, which a template with a scale set doesn't use, doesn't decide it
     */
    static boolean isSsh(AzureVMAgentTemplate template) {
        return template.getLauncher() == null || template.getLauncher() instanceof AzureSSHLauncher;
    }

    /**
     * Makes the agent for an instance the template added to its scale set.
     *
     * <p>Idle agents are not stopped, whatever the template says, as the instance of a stopped agent would still
     * take a place in the scale set, so they are deleted instead.
     */
    static AzureVMAgent createAgent(ProvisioningActivity.Id id, AzureVMAgentTemplate template, AzureVMCloud cloud,
                                    ScaleSetInstance instance, ScaleSetService.InstanceDetails details)
            throws AzureCloudException, Descriptor.FormException, IOException {
        return createAgent(id, template, cloud, instance, details,
                isSsh(template) ? InitScriptFetcher.templateScript(template) : template.getInlineInitScript());
    }

    /**
     * @param initScript the template's init script, as fetched for the whole scale out
     */
    static AzureVMAgent createAgent(ProvisioningActivity.Id id, AzureVMAgentTemplate template, AzureVMCloud cloud,
                                    ScaleSetInstance instance, ScaleSetService.InstanceDetails details,
                                    String initScript)
            throws AzureCloudException, Descriptor.FormException, IOException {
        boolean ssh = isSsh(template);
        UniformScaleSet scaleSet = template.getScaleSet();
        String sshConfig = ssh && template.getLauncher() != null
                ? ((AzureSSHLauncher) template.getLauncher()).getSshConfig() : null;
        AzureVMAgent agent = new AzureVMAgent(
                id,
                instance.getAgentName(),
                template.getTemplateName(),
                template.getTemplateDesc(),
                details.osType(),
                Util.fixNull(template.getAgentWorkspace()),
                template.getNoOfParallelJobs(),
                template.getUsageMode(),
                template.getLabels(),
                cloud.getDisplayName(),
                template.getCredentialsId(),
                null,
                null,
                sshConfig,
                template.getJvmOptions(),
                false,
                false,
                null,
                template.getRetentionStrategy(),
                // SSH agents run their init script once connected, inbound agents were started by it
                ssh ? initScript : template.getInlineInitScript(),
                template.getTerminateScript(),
                cloud.getAzureCredentialsId(),
                ssh ? Constants.LAUNCH_METHOD_SSH : Constants.LAUNCH_METHOD_JNLP,
                CleanUpAction.DEFAULT,
                null,
                instance.getResourceGroup(),
                // the template's operating system settings describe virtual machines, not the scale set
                scaleSet == null || scaleSet.isExecuteInitScriptAsRoot(),
                template.getDoNotUseMachineIfInitFails(),
                false,
                false,
                false,
                false,
                null,
                template,
                details.privateIp(),
                template.getJavaPath(),
                template.getRemotingOptions(),
                false);
        agent.setScaleSetInstance(instance);
        setDetails(agent, details);
        return agent;
    }

    /**
     * Scale set instances are reached on their private IP address, as they have no public one of their own.
     */
    static void setDetails(AzureVMAgent agent, ScaleSetService.InstanceDetails details) {
        agent.setPublicDNSName(details.privateIp());
        agent.setPrivateIP(details.privateIp());
        agent.setPublicIP("");
        agent.setSshPort(Constants.DEFAULT_SSH_PORT);
    }

    /**
     * Deletes the instances the plugin added to scale sets that have had no agent for longer than
     * {@link #ORPHAN_GRACE_MILLIS}, such as when Jenkins stopped while provisioning them, and forgets the instances
     * that no longer exist. Instances kept for the "keep failed deployments" setting of their template, and
     * instances the plugin didn't add, are left alone.
     *
     * @param clouds    the clouds, which have the credentials for their instances
     * @param attached  the instances of the agents in Jenkins, see {@link #attachedInstances}
     * @param registry  the instances the plugin added
     * @param now       the time now, in milliseconds since the epoch
     */
    static void cleanUp(Collection<AzureVMCloud> clouds, Set<ScaleSetInstance> attached,
                        ScaleSetInstanceRegistry registry, long now) {
        findInstancesOfAbandonedScaleOuts(clouds, registry);
        // by cloud, then by scale set
        Map<String, Map<List<String>, List<ScaleSetInstanceRegistry.Entry>>> entries = new HashMap<>();
        for (ScaleSetInstanceRegistry.Entry entry : registry.getEntries()) {
            ScaleSetInstance instance = entry.getInstance();
            entries.computeIfAbsent(entry.getCloudName(), cloud -> new HashMap<>())
                    .computeIfAbsent(List.of(instance.getResourceGroup(), instance.getScaleSetName()),
                            scaleSet -> new ArrayList<>())
                    .add(entry);
        }
        for (AzureVMCloud cloud : clouds) {
            Map<List<String>, List<ScaleSetInstanceRegistry.Entry>> scaleSets = entries.get(cloud.getCloudName());
            if (scaleSets == null) {
                continue;
            }
            for (List<ScaleSetInstanceRegistry.Entry> scaleSetEntries : scaleSets.values()) {
                try {
                    cleanUp(cloud.getServiceDelegate().getScaleSets(), scaleSetEntries, attached, registry, now);
                } catch (RuntimeException e) {
                    LOGGER.log(Level.WARNING, "Could not clean up the instances of scale set "
                            + scaleSetEntries.get(0).getInstance().getScaleSetName(), e);
                }
            }
        }
    }

    /**
     * Records the instances that scale outs added that were never seen to finish, such as when Jenkins stopped while
     * they ran, so that those without an agent are deleted like any other.
     */
    /**
     * @return the instances a scale out added, without those a later scale out of the same scale set added, which
     *         are that one's; null while the scale set is changing
     */
    @CheckForNull
    static List<ScaleSetInstance> addedBy(AzureVMCloud cloud, ScaleSetInstanceRegistry.PendingScaleOut scaleOut,
                                          ScaleSetInstanceRegistry registry) {
        ScaleSetService scaleSets = cloud.getServiceDelegate().getScaleSets();
        List<ScaleSetInstance> added = scaleSets.instancesAddedSince(scaleOut.getResourceGroup(),
                scaleOut.getScaleSetName(), scaleOut.getScaleSetId(), scaleOut.getBefore());
        if (added == null) {
            return null;
        }
        List<ScaleSetInstance> own = new ArrayList<>(added);
        for (ScaleSetInstanceRegistry.PendingScaleOut later : registry.getPendingScaleOuts()) {
            if (later == scaleOut || later.getStarted() <= scaleOut.getStarted()
                    || !later.getCloudName().equals(scaleOut.getCloudName())
                    || !later.getResourceGroup().equalsIgnoreCase(scaleOut.getResourceGroup())
                    || !later.getScaleSetName().equalsIgnoreCase(scaleOut.getScaleSetName())) {
                continue;
            }
            List<ScaleSetInstance> addedLater = scaleSets.instancesAddedSince(later.getResourceGroup(),
                    later.getScaleSetName(), later.getScaleSetId(), later.getBefore());
            if (addedLater == null) {
                return null;
            }
            own.removeAll(addedLater);
        }
        return own;
    }

    private static void findInstancesOfAbandonedScaleOuts(Collection<AzureVMCloud> clouds,
                                                          ScaleSetInstanceRegistry registry) {
        for (ScaleSetInstanceRegistry.PendingScaleOut scaleOut : registry.getAbandonedScaleOuts()) {
            for (AzureVMCloud cloud : clouds) {
                if (!cloud.getCloudName().equals(scaleOut.getCloudName())) {
                    continue;
                }
                try {
                    List<ScaleSetInstance> added = addedBy(cloud, scaleOut, registry);
                    if (added == null) {
                        LOGGER.log(Level.FINE, "Scale set {0} is still changing, looking for the instances it "
                                + "added later", scaleOut.getScaleSetName());
                    } else {
                        registry.resolve(scaleOut, added);
                    }
                } catch (RuntimeException e) {
                    LOGGER.log(Level.WARNING, "Could not find the instances added to scale set "
                            + scaleOut.getScaleSetName(), e);
                }
            }
        }
    }

    /**
     * @return the instances of the scale set agents among the nodes: a node of another kind, or of another
     *     instance, that has an instance's name is not its agent
     */
    static Set<ScaleSetInstance> attachedInstances(Collection<? extends Node> nodes) {
        Set<ScaleSetInstance> instances = new HashSet<>();
        for (Node node : nodes) {
            if (node instanceof AzureVMAgent agent && agent.getScaleSetInstance() != null) {
                instances.add(agent.getScaleSetInstance());
            }
        }
        return instances;
    }

    private static void cleanUp(ScaleSetService service, List<ScaleSetInstanceRegistry.Entry> scaleSetEntries,
                                Set<ScaleSetInstance> attached, ScaleSetInstanceRegistry registry, long now) {
        ScaleSetInstance first = scaleSetEntries.get(0).getInstance();
        Set<ScaleSetInstance> existing;
        try {
            existing = service.instances(first.getResourceGroup(), first.getScaleSetName());
        } catch (ManagementException e) {
            if (e.getResponse() == null || e.getResponse().getStatusCode() != HttpURLConnection.HTTP_NOT_FOUND) {
                throw e;
            }
            // the scale set was deleted, and its instances with it
            existing = Set.of();
        }
        for (ScaleSetInstanceRegistry.Entry entry : scaleSetEntries) {
            ScaleSetInstance instance = entry.getInstance();
            // an instance of another scale set created since under the same name is not the same instance
            if (!existing.contains(instance)) {
                LOGGER.log(Level.FINE, "Scale set instance {0} no longer exists", instance);
                registry.unregister(instance);
            } else if (attached.contains(instance)) {
                registry.hasAgent(instance);
            } else if (!entry.isKept()
                    && now - registry.noAgent(instance, now) > ORPHAN_GRACE_MILLIS) {
                LOGGER.log(Level.INFO, "Deleting scale set instance {0}, which has no agent", instance);
                try {
                    service.deleteInstance(instance);
                    registry.unregister(instance);
                } catch (AzureCloudException e) {
                    LOGGER.log(Level.WARNING, "Could not delete scale set instance " + instance, e);
                }
            }
        }
    }

    /**
     * @return the counts of virtual machines by template, with the instances the plugin added to scale sets for
     *     the templates of the cloud
     */
    static Map<String, Integer> withInstanceCounts(String cloudName, Map<String, Integer> virtualMachineCounts,
                                                   ScaleSetInstanceRegistry registry) {
        Map<String, Integer> counts = new TreeMap<>(virtualMachineCounts);
        registry.countsByTemplate(cloudName).forEach((template, count) -> counts.merge(template, count, Integer::sum));
        return counts;
    }

    /**
     * Verifies a template whose agents come from a scale set: its settings for agents, and that the scale set
     * exists, can be read with the cloud's credentials, is Uniform and doesn't overprovision. The settings that
     * describe virtual machines are not used, so they are not verified.
     *
     * @return the problems, empty if there are none
     */
    static List<String> verify(AzureVMAgentTemplate template, AzureVMManagementServiceDelegate delegate,
                               String cloudResourceGroup) {
        List<String> errors = new ArrayList<>();
        addIfFailed(errors, TemplateVerifier.verifyNoOfExecutors(String.valueOf(template.getNoOfParallelJobs())));
        if (template.getRetentionStrategy() instanceof AzureVMCloudBaseRetentionStrategy strategy) {
            addIfFailed(errors, TemplateVerifier.verifyRetentionTime(strategy));
        }
        addIfFailed(errors, TemplateVerifier.verifyJvmOptions(template.getJvmOptions()));
        if (isSsh(template)) {
            try {
                AzureUtil.getCredentials(template.getCredentialsId());
            } catch (AzureCloudException e) {
                errors.add(e.getMessage());
            }
            if (template.getLauncher() instanceof AzureSSHLauncher ssh) {
                addIfFailed(errors, TemplateVerifier.verifySshConfig(ssh.getSshConfig()));
            }
        } else {
            if (template.getInitScript() == null) {
                errors.add(Messages.UniformScaleSet_Inbound_Needs_Init_Script());
            }
            if (Util.fixEmptyAndTrim(JenkinsLocationConfiguration.get().getUrl()) == null) {
                errors.add(Messages.UniformScaleSet_Inbound_Needs_Jenkins_Url());
            }
        }
        UniformScaleSet scaleSet = template.getScaleSet();
        if (scaleSet != null) {
            errors.addAll(delegate.getScaleSets().verify(scaleSet.resolveResourceGroup(cloudResourceGroup),
                    scaleSet.getName()));
        }
        return errors;
    }

    private static void addIfFailed(List<String> errors, String result) {
        if (!Constants.OP_SUCCESS.equalsIgnoreCase(result)) {
            errors.add(result);
        }
    }

    /**
     * Verifies a template whose agents come from a scale set, for the Verify button of the template page.
     */
    static FormValidation verifyForm(AzureVMAgentTemplate template, AzureVMManagementServiceDelegate delegate,
                                     String cloudResourceGroup) {
        List<String> errors = verify(template, delegate, cloudResourceGroup);
        if (!errors.isEmpty()) {
            StringBuilder message = new StringBuilder(Messages.Azure_GC_Template_Error_List()).append("\n");
            for (int i = 0; i < errors.size(); i++) {
                message.append(i + 1).append(": ").append(errors.get(i)).append("\n");
            }
            return FormValidation.error(message.toString());
        }
        if (template.isShutdownOnIdle()) {
            return FormValidation.warning(Messages.UniformScaleSet_No_Shutdown());
        }
        return FormValidation.ok(Messages.Azure_Template_Config_Success());
    }
}
