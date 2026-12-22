package com.microsoft.azure.vmagent;

import com.microsoft.azure.vmagent.exceptions.AzureCloudException;
import com.microsoft.azure.vmagent.launcher.AzureSSHLauncher;
import com.microsoft.azure.vmagent.scaleset.ScaleSetInstance;
import com.microsoft.azure.vmagent.scaleset.ScaleSetService;
import com.microsoft.azure.vmagent.util.CleanUpAction;
import com.microsoft.azure.vmagent.util.Constants;
import com.microsoft.azure.vmagent.util.InitScriptFetcher;
import hudson.Util;
import hudson.model.Descriptor;
import java.io.IOException;
import org.jenkinsci.plugins.cloudstats.ProvisioningActivity;

/**
 * Agents on the instances of an existing Uniform scale set.
 */
final class ScaleSetAgents {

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
        boolean ssh = isSsh(template);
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
                ssh ? InitScriptFetcher.templateScript(template) : template.getInitScript(),
                template.getTerminateScript(),
                cloud.getAzureCredentialsId(),
                ssh ? Constants.LAUNCH_METHOD_SSH : Constants.LAUNCH_METHOD_JNLP,
                CleanUpAction.DEFAULT,
                null,
                instance.getResourceGroup(),
                template.getExecuteInitScriptAsRoot(),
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
}
