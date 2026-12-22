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

import com.azure.resourcemanager.compute.models.OperatingSystemTypes;
import com.microsoft.azure.util.AzureCredentials;
import com.microsoft.azure.vmagent.exceptions.AzureCloudException;
import com.microsoft.azure.vmagent.remote.AzureVMAgentSSHLauncher;
import com.microsoft.azure.vmagent.scaleset.ScaleSetInstance;
import com.microsoft.azure.vmagent.util.CleanUpAction;
import com.microsoft.azure.vmagent.util.Constants;
import edu.umd.cs.findbugs.annotations.CheckForNull;
import edu.umd.cs.findbugs.annotations.NonNull;
import edu.umd.cs.findbugs.annotations.Nullable;
import hudson.Extension;
import hudson.model.Computer;
import hudson.model.Descriptor.FormException;
import hudson.model.TaskListener;
import hudson.slaves.AbstractCloudComputer;
import hudson.slaves.AbstractCloudSlave;
import hudson.slaves.ComputerLauncher;
import hudson.slaves.EnvironmentVariablesNodeProperty;
import hudson.slaves.JNLPLauncher;
import hudson.slaves.NodeProperty;
import hudson.slaves.NodePropertyDescriptor;
import hudson.slaves.OfflineCause;
import hudson.slaves.RetentionStrategy;
import hudson.slaves.SlaveComputer;
import hudson.util.DescribableList;
import hudson.util.FormValidation;
import hudson.util.LogTaskListener;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.logging.Level;
import java.util.logging.Logger;
import jenkins.model.Jenkins;
import org.apache.commons.lang3.StringUtils;
import org.jenkinsci.plugins.cloudstats.CloudStatistics;
import org.jenkinsci.plugins.cloudstats.ProvisioningActivity;
import org.jenkinsci.plugins.cloudstats.TrackedItem;
import org.jvnet.localizer.Localizable;
import org.kohsuke.stapler.DataBoundConstructor;
import org.kohsuke.stapler.QueryParameter;
import org.kohsuke.stapler.interceptor.RequirePOST;

public class AzureVMAgent extends AbstractCloudSlave implements TrackedItem {

    private static final long serialVersionUID = -760014706860995557L;

    private static final String REMOTE_TERMINATE_FILE_NAME = "terminate.sh";

    private static final String REMOTE_TERMINATE_FILE_NAME_WINDOWS = "/terminate.ps1";

    private ProvisioningActivity.Id provisioningId;

    private final String cloudName;

    private final String vmCredentialsId;

    private final String azureCredentialsId;

    private final String sshPrivateKey;

    private final String sshPassPhrase;

    private final String jvmOptions;

    private boolean shutdownOnIdle;

    private final int retentionTimeInMin;

    private final String agentLaunchMethod;

    private final String initScript;

    private final String terminateScript;

    private final String deploymentName;

    private final OperatingSystemTypes osType;

    // set during post create step
    private String publicDNSName;

    private String publicIP;

    private String privateIP;

    private int sshPort;

    private String sshConfig;

    private final Mode mode;

    private String templateName;

    private CleanUpAction cleanUpAction;

    private Localizable cleanUpReason;

    private String resourceGroupName;

    private static final Logger LOGGER = Logger.getLogger(AzureVMAgent.class.getName());

    private final boolean executeInitScriptAsRoot;

    private final boolean doNotUseMachineIfInitFails;

    private final boolean enableMSI;

    private final boolean enableUAMI;

    private final boolean ephemeralOSDisk;

    private final boolean encryptionAtHost;

    private final String uamiID;

    private final boolean disableWindowsUpdates;

    private String javaPath;

    private String remotingOptions;

    private boolean eligibleForReuse;

    /** How many builds the agent has accepted, for the maximum number of uses of its retention strategy. */
    private int uses;

    /** Whether the agent has accepted its maximum number of builds, so that it is deleted rather than reused. */
    private boolean retired;

    /**
     * Whether the init script of the agent's scale set instance is running, which checks that the agent can take
     * builds; still set when the agent is loaded if a restart cut the script short.
     */
    private boolean initializing;

    /** Whether the launcher reported its last failure to launch the agent to the template itself. */
    private transient volatile boolean launchFailureReported;

    private final AzureVMAgentTemplate template;

    private long creationTime;

    /** The scale set instance the agent runs on, null for an agent on a virtual machine of its own. */
    @CheckForNull
    private ScaleSetInstance scaleSetInstance;

    @DataBoundConstructor
    public AzureVMAgent(
            String name,
            String templateName,
            String nodeDescription,
            OperatingSystemTypes osType,
            String remoteFS,
            int numExecutors,
            Mode mode,
            String label,
            ComputerLauncher launcher,
            RetentionStrategy<AzureVMComputer> retentionStrategy,
            String fqdn,
            String cloudName,
            String vmCredentialsId,
            String sshPrivateKey,
            String sshPassPhrase,
            String sshConfig,
            String jvmOptions,
            boolean shutdownOnIdle,
            boolean eligibleForReuse,
            String deploymentName,
            int retentionTimeInMin,
            String initScript,
            String terminateScript,
            String azureCredentialsId,
            AzureCredentials.ServicePrincipal servicePrincipal,
            String agentLaunchMethod,
            CleanUpAction cleanUpAction,
            Localizable cleanUpReason,
            String resourceGroupName,
            boolean executeInitScriptAsRoot,
            boolean doNotUseMachineIfInitFails,
            boolean enableMSI,
            boolean enableUAMI,
            boolean ephemeralOSDisk,
            boolean encryptionAtHost,
            String uamiID,
            String javaPath,
            String remotingOptions,
            boolean disableWindowsUpdates,
            AzureVMAgentTemplate template) throws FormException, IOException {

        super(name, remoteFS, launcher);
        setNodeDescription(nodeDescription);
        setNumExecutors(numExecutors);
        setMode(mode);
        setLabelString(label);
        setRetentionStrategy(retentionStrategy);
        setNodeProperties(getNodeProperties(fqdn, template));

        this.cloudName = cloudName;
        this.templateName = templateName;
        this.vmCredentialsId = vmCredentialsId;
        this.azureCredentialsId = azureCredentialsId;
        this.sshPrivateKey = sshPrivateKey;
        this.sshPassPhrase = sshPassPhrase;
        this.sshConfig = sshConfig;
        this.jvmOptions = jvmOptions;
        this.shutdownOnIdle = shutdownOnIdle;
        this.eligibleForReuse = eligibleForReuse;
        this.deploymentName = deploymentName;
        this.retentionTimeInMin = retentionTimeInMin;
        this.initScript = initScript;
        this.terminateScript = terminateScript;
        this.osType = osType;
        this.mode = mode;
        this.agentLaunchMethod = agentLaunchMethod;
        if (javaPath == null) {
            this.javaPath = "java";
        } else {
            this.javaPath = javaPath;
        }
        this.remotingOptions = remotingOptions;
        this.setCleanUpAction(cleanUpAction);
        this.setCleanUpReason(cleanUpReason);
        this.resourceGroupName = resourceGroupName;
        this.executeInitScriptAsRoot = executeInitScriptAsRoot;
        this.doNotUseMachineIfInitFails = doNotUseMachineIfInitFails;
        this.enableMSI = enableMSI;
        this.enableUAMI = enableUAMI;
        this.ephemeralOSDisk = ephemeralOSDisk;
        this.encryptionAtHost = encryptionAtHost;
        this.uamiID = uamiID;
        this.disableWindowsUpdates = disableWindowsUpdates;
        this.template = template;
        this.creationTime = System.currentTimeMillis();
    }

    private static List<NodeProperty<?>> getNodeProperties(
            String fqdn, AzureVMAgentTemplate template
    ) {
        List<NodeProperty<?>> nodeProperties = new ArrayList<>(template.getNodeProperties());
        DescribableList<NodeProperty<?>, NodePropertyDescriptor> templateNodeProperties = template.getNodeProperties();
        EnvironmentVariablesNodeProperty envVarsNodeProperty = templateNodeProperties
                .get(EnvironmentVariablesNodeProperty.class);

        List<EnvironmentVariablesNodeProperty.Entry> newEntries = new ArrayList<>();
        if (envVarsNodeProperty != null) {
            nodeProperties.remove(envVarsNodeProperty);
            newEntries.addAll(envVarsNodeProperty.getEnv());
        }
        newEntries.add(new EnvironmentVariablesNodeProperty.Entry("FQDN", fqdn));
        nodeProperties.add(new EnvironmentVariablesNodeProperty(newEntries));

        return nodeProperties;
    }

    public AzureVMAgent(
            ProvisioningActivity.Id id,
            String name,
            String templateName,
            String nodeDescription,
            OperatingSystemTypes osType,
            String remoteFS,
            int numExecutors,
            Mode mode,
            String label,
            String cloudName,
            String vmCredentialsId,
            String sshPrivateKey,
            String sshPassPhrase,
            String sshConfig,
            String jvmOptions,
            boolean shutdownOnIdle,
            boolean eligibleForReuse,
            String deploymentName,
            RetentionStrategy<AzureVMComputer> retentionStrategy,
            String initScript,
            String terminateScript,
            String azureCredentialsId,
            String agentLaunchMethod,
            CleanUpAction cleanUpAction,
            Localizable cleanUpReason,
            String resourceGroupName,
            boolean executeInitScriptAsRoot,
            boolean doNotUseMachineIfInitFails,
            boolean enableMSI,
            boolean enableUAMI,
            boolean ephemeralOSDisk,
            boolean encryptionAtHost,
            String uamiID,
            AzureVMAgentTemplate template,
            String fqdn,
            String javaPath,
            String remotingOptions,
            boolean disableWindowsUpdates
    ) throws FormException, IOException {
        this(name,
                templateName,
                nodeDescription,
                osType,
                remoteFS,
                numExecutors,
                mode,
                label,
                agentLaunchMethod.equalsIgnoreCase("SSH")
                        ? new AzureVMAgentSSHLauncher() : new JNLPLauncher(),
                retentionStrategy,
                fqdn,
                cloudName,
                vmCredentialsId,
                sshPrivateKey,
                sshPassPhrase,
                sshConfig,
                jvmOptions,
                shutdownOnIdle,
                eligibleForReuse,
                deploymentName,
                template.getRetentionTimeInMin(),
                initScript,
                terminateScript,
                azureCredentialsId,
                null,
                agentLaunchMethod,
                cleanUpAction,
                cleanUpReason,
                resourceGroupName,
                executeInitScriptAsRoot,
                doNotUseMachineIfInitFails,
                enableMSI,
                enableUAMI,
                ephemeralOSDisk,
                encryptionAtHost,
                uamiID,
                javaPath,
                remotingOptions,
                disableWindowsUpdates,
                template
        );

        this.provisioningId = id;
    }

    public String getCloudName() {
        return cloudName;
    }

    @Override
    public Mode getMode() {
        return mode;
    }

    public String getJavaPath() {
        if (javaPath == null) {
            return "java";
        }

        return javaPath;
    }

    public String getRemotingOptions() {
        return remotingOptions;
    }

    public String getVMCredentialsId() {
        return vmCredentialsId;
    }

    public String getSshPrivateKey() {
        return sshPrivateKey;
    }

    public OperatingSystemTypes getOsType() {
        return osType;
    }

    public String getSshPassPhrase() {
        return sshPassPhrase;
    }

    public String getDeploymentName() {
        return deploymentName;
    }

    public CleanUpAction getCleanUpAction() {
        return cleanUpAction;
    }

    public Localizable getCleanUpReason() {
        return cleanUpReason;
    }

    private void setCleanUpAction(CleanUpAction cleanUpAction) {
        // a retired agent is deleted, whatever else wants to shut it down or keep it; blocking is for its deletion
        if (retired && cleanUpAction != CleanUpAction.BLOCK) {
            cleanUpAction = CleanUpAction.DELETE;
        }
        // Translate a default cleanup action into what we want for a particular
        // node
        if (cleanUpAction == CleanUpAction.DEFAULT) {
            if (isShutdownOnIdle()) {
                cleanUpAction = CleanUpAction.SHUTDOWN;
            } else {
                cleanUpAction = CleanUpAction.DELETE;
            }
        }
        this.cleanUpAction = cleanUpAction;
    }

    private void setCleanUpReason(Localizable cleanUpReason) {
        this.cleanUpReason = cleanUpReason;
    }

    /**
     * Clear the cleanup action and reset to the default behavior.
     */
    public void clearCleanUpAction() {
        if (retired) {
            return;
        }
        CleanUpAction before = cleanUpAction;
        Localizable reasonBefore = cleanUpReason;
        setCleanUpAction(CleanUpAction.DEFAULT);
        setCleanUpReason(null);

        Computer computer = toComputer();
        if (computer != null) {
            computer.setTemporaryOfflineCause(null);
        }
        // a reason left saved would bring the agent's last shutdown back after a restart
        if (cleanUpAction != before || reasonBefore != null) {
            saveQuietly();
        }
    }

    /**
     * Block any cleanup from happening, while the agent is started or deleted. A block saved with other changes
     * is dropped when the agent is loaded, so that an agent is not left blocked by a restart.
     */
    public void blockCleanUpAction() {
        setCleanUpAction(CleanUpAction.BLOCK);
        setCleanUpReason(null);
    }

    @Override
    protected Object readResolve() {
        // a block lasts only while the agent is started or deleted, which a restart interrupted; an agent that was
        // being deleted is retired, so it is still deleted
        if (cleanUpAction == CleanUpAction.BLOCK) {
            // a stopped agent is kept to be started again, also one the post-build action stopped whose template
            // deletes idle agents; a retired one is still deleted
            setCleanUpAction(eligibleForReuse ? CleanUpAction.SHUTDOWN : CleanUpAction.DEFAULT);
        }
        // the init script's result was never checked, so the agent takes no builds and is deleted
        if (initializing) {
            initializing = false;
            retired = true;
            eligibleForReuse = false;
            setCleanUpAction(CleanUpAction.DELETE);
            setCleanUpReason(Messages._Agent_Initialization_Interrupted());
        }
        return super.readResolve();
    }

    public boolean isLaunchFailureReported() {
        return launchFailureReported;
    }

    public void setLaunchFailureReported(boolean launchFailureReported) {
        this.launchFailureReported = launchFailureReported;
    }

    public boolean isCleanUpBlocked() {
        return getCleanUpAction() == CleanUpAction.BLOCK;
    }

    public void setCleanUpAction(CleanUpAction action, Localizable reason) {
        if (action != CleanUpAction.DELETE && action != CleanUpAction.SHUTDOWN) {
            throw new IllegalStateException("Only use this method to set explicit cleanup operations");
        }
        if (action == CleanUpAction.SHUTDOWN && scaleSetInstance != null) {
            // stopping is not supported for the instances of scale sets, they are deleted instead
            action = CleanUpAction.DELETE;
        }
        AzureVMComputer computer = (AzureVMComputer) this.toComputer();
        if (computer != null) {
            // Set the machine temporarily offline machine with an offline reason.
            if (action == CleanUpAction.SHUTDOWN) {
                computer.setTemporaryOfflineCause(new OfflineCause.IdleOfflineCause());
            } else {
                computer.setTemporaryOfflineCause(OfflineCause.create(reason));
            }
        }
        CleanUpAction before = cleanUpAction;
        Localizable reasonBefore = cleanUpReason;
        setCleanUpAction(action);
        setCleanUpReason(reason);
        if (cleanUpAction != before || reason != reasonBefore) {
            saveQuietly();
        }
    }

    public String getJvmOptions() {
        return jvmOptions;
    }

    public boolean isShutdownOnIdle() {
        // the instance of a stopped agent would still take a place in its scale set, so it is deleted instead
        return shutdownOnIdle && scaleSetInstance == null;
    }

    public void setShutdownOnIdle(boolean shutdownOnIdle) {
        this.shutdownOnIdle = shutdownOnIdle;
    }

    /**
     * Counts a build the agent accepted, saving the count so that it survives a restart.
     *
     * @return how many builds the agent has accepted, including this one
     */
    public synchronized int countUse() {
        uses++;
        saveQuietly();
        return uses;
    }

    public boolean isInitializing() {
        return initializing;
    }

    /**
     * Saves the agent when it is in Jenkins, so that an agent whose init script a restart cut short is deleted.
     */
    public void setInitializing(boolean initializing) {
        this.initializing = initializing;
        Jenkins jenkins = Jenkins.getInstanceOrNull();
        if (jenkins != null && jenkins.getNode(getNodeName()) == this) {
            saveQuietly();
        }
    }

    /**
     * @return whether the agent has accepted its maximum number of builds, see {@link #retire}
     */
    public boolean isRetired() {
        return retired;
    }

    /**
     * Stops the agent accepting builds, for good: once its builds finish it is deleted, rather than shut down to
     * be reused, whatever else sets its cleanup action, and also after a restart.
     */
    public synchronized void retire(Localizable reason) {
        retired = true;
        eligibleForReuse = false;
        setCleanUpAction(CleanUpAction.DELETE, reason);
        saveQuietly();
    }

    private void saveQuietly() {
        try {
            save();
        } catch (IOException | RuntimeException e) {
            LOGGER.log(Level.WARNING, "Could not save agent " + getNodeName(), e);
        }
    }

    public boolean isEligibleForReuse() {
        return eligibleForReuse;
    }

    /**
     * Saves the agent when this changes, so that a stopped agent is still reused after a restart.
     */
    public void setEligibleForReuse(boolean eligibleForReuse) {
        boolean before = this.eligibleForReuse;
        this.eligibleForReuse = eligibleForReuse && !retired;
        if (this.eligibleForReuse != before) {
            saveQuietly();
        }
    }

    public String getPublicDNSName() {
        return publicDNSName;
    }

    public void setPublicDNSName(String publicDNSName) {
        this.publicDNSName = publicDNSName;
    }

    public int getSshPort() {
        return sshPort;
    }

    public void setSshPort(int sshPort) {
        this.sshPort = sshPort;
    }

    public String getSshConfig() {
        return sshConfig;
    }

    public String getPublicIP() {
        return publicIP;
    }

    public void setPublicIP(String publicIP) {
        this.publicIP = publicIP;
    }

    public String getPrivateIP() {
        return privateIP;
    }

    public void setPrivateIP(String privateIP) {
        this.privateIP = privateIP;
    }

    public int getRetentionTimeInMin() {
        return retentionTimeInMin;
    }

    public String getInitScript() {
        return initScript;
    }

    public String getTerminateScript() {
        return terminateScript;
    }

    public String getAgentLaunchMethod() {
        return agentLaunchMethod;
    }

    public String getTemplateName() {
        return templateName;
    }

    public void setTemplateName(String templateName) {
        this.templateName = templateName;
    }

    public String getResourceGroupName() {
        return resourceGroupName;
    }

    public boolean getExecuteInitScriptAsRoot() {
        return executeInitScriptAsRoot;
    }

    public boolean getDoNotUseMachineIfInitFails() {
        return doNotUseMachineIfInitFails;
    }

    public boolean isDisableWindowsUpdates() {
        return disableWindowsUpdates;
    }

    public boolean isEnableMSI() {
        return enableMSI;
    }

    public boolean isEnableUAMI() {
        return enableUAMI;
    }

    public boolean isEphemeralOSDisk() {
        return ephemeralOSDisk;
    }

    public boolean isEncryptionAtHost() {
        return encryptionAtHost;
    }

    public AzureVMAgentTemplate getTemplate() {
        return template;
    }

    public long getCreationTime() {
        return creationTime;
    }

    /**
     * @return the instance of a Uniform scale set the agent runs on, or null for an agent on a virtual machine of
     *     its own
     */
    @CheckForNull
    public ScaleSetInstance getScaleSetInstance() {
        return scaleSetInstance;
    }

    public void setScaleSetInstance(@CheckForNull ScaleSetInstance scaleSetInstance) {
        this.scaleSetInstance = scaleSetInstance;
    }

    @Override
    protected void _terminate(TaskListener arg0) throws IOException, InterruptedException {
        //TODO: Check when this method is getting called and code accordingly
        LOGGER.log(Level.INFO, "Terminate called for agent {0}", getNodeName());

        ProvisioningActivity activity = CloudStatistics.get().getActivityFor(this);
        if (activity != null) {
            activity.enterIfNotAlready(ProvisioningActivity.Phase.COMPLETED);
        }
    }

    @Override
    public AbstractCloudComputer<AzureVMAgent> createComputer() {
        LOGGER.log(Level.FINE, "Starting agent {0}", this.getDisplayName());
        return new AzureVMComputer(this);
    }

    @CheckForNull
    public AzureVMCloud getCloud() {
        return (AzureVMCloud) Jenkins.get().getCloud(cloudName);
    }

    /**
     * Shuts the agent down and then keeps it from the clean up, as the clean up does for an agent waiting to be
     * stopped. Both happen under the agent's lock, which an agent being started again takes too, so such an agent is
     * neither shut down nor blocked from the clean up once it has started.
     *
     * @param reason why the agent is shut down
     */
    public synchronized void shutdownAndBlockCleanUp(Localizable reason) throws AzureCloudException {
        if (AzureVMCloud.isStarting(this)) {
            LOGGER.log(Level.INFO, "Agent {0} is being started again, not shutting it down", getDisplayName());
            return;
        }
        shutdown(reason);
        blockCleanUpAction();
    }

    /**
     * Stops the agent's VM, so that it can be started again.
     *
     * @throws AzureCloudException if Azure didn't stop it, in which case the agent isn't taken for a stopped one
     */
    public synchronized void shutdown(Localizable reason) throws AzureCloudException {
        // a stopped agent being started again blocks its clean up while it holds this lock, see AzureVMCloud
        if (AzureVMCloud.isStarting(this)) {
            LOGGER.log(Level.INFO, "Agent {0} is being started again, not shutting it down", getDisplayName());
            return;
        }
        if (scaleSetInstance != null) {
            // stopping is not supported for the instances of scale sets, they are deleted instead
            try {
                deprovision(reason);
            } catch (Exception e) {
                LOGGER.log(Level.WARNING, "Could not delete agent " + getNodeName() + " instead of stopping it", e);
                setCleanUpAction(CleanUpAction.DELETE, reason);
            }
            return;
        }
        if (isEligibleForReuse()) {
            LOGGER.log(Level.INFO, "Agent {0} is shut down", this.
                    getDisplayName());
            return;
        }


        LOGGER.log(Level.INFO, "Add suspended status for node {0}", this.getNodeName());
        SlaveComputer computer = this.getComputer();
        if (computer == null) {
            LOGGER.log(Level.INFO, "Could not retrieve computer for agent {0}", this.getDisplayName());
            return;
        }
        computer.setAcceptingTasks(false);
        computer.setTemporaryOfflineCause(new OfflineCause.IdleOfflineCause());
        LOGGER.log(Level.INFO, "Shutting down agent {0}", this.getDisplayName());

        AzureVMManagementServiceDelegate serviceDelegate = getServiceDelegate();
        if (serviceDelegate != null) {
            serviceDelegate.shutdownVirtualMachine(this);
        }

        // only once it is shut down: a VM still running isn't one to start again
        setEligibleForReuse(true);

    }

    /**
     * Delete node in Azure and in Jenkins.
     *
     * @throws Exception On error
     */
    public synchronized void deprovision(Localizable reason) throws Exception {
        SlaveComputer computer = this.getComputer();
        if (Jenkins.get().getNode(this.name) == null || computer == null) {
            return;
        }

        LOGGER.log(Level.INFO, "Deprovision called for agent {0}, for reason: {1}",
                new Object[]{this.getDisplayName(), reason == null ? "Unknown reason" : reason.toString()});

        computer.setAcceptingTasks(false);

        ComputerLauncher launcher = computer.getLauncher();

        if ((launcher instanceof AzureVMAgentSSHLauncher azureLauncher)) {
            PrintStream terminateStream = new LogTaskListener(LOGGER, Level.INFO).getLogger();

            final boolean isUnix = this.getOsType().equals(OperatingSystemTypes.LINUX);
            boolean skipTerminateScript = StringUtils.isBlank(terminateScript);
            // Check if VM is already stopped or stopping or getting deleted ,
            // if yes then there is no point in trying to connect
            // Added this check - since after restarting jenkins controller,
            // jenkins is trying to connect to all the agents although agents are suspended.
            // This still means that a delete agent will eventually get cleaned up.
            try {
                if (!this.isVMAliveOrHealthy()) {
                    LOGGER.log(Level.INFO,
                            "Agent {0} is shut down, deleted, etc. "
                                    + "Not attempting to connect",
                            computer.getName());
                    skipTerminateScript = true;
                }
            } catch (Exception e1) {
                // ignoring exception purposefully
            }

            LOGGER.fine("Template terminate script, " + template.getTerminateScript());
            try {
                // Executing script only if script is not executed even once
                String command;
                if (isUnix) {
                    command = "test -e ~/.azure-agent-terminate";
                } else {
                    command = "dir C:\\.azure-agent-terminate";
                }
                if (!skipTerminateScript
                        && azureLauncher.executeRemoteCommand(this, command, terminateStream, isUnix) != 0) {
                    LOGGER.info("Terminate script present for " + computer.getName()
                    + " preparing to execute script remotely");
                    if (isUnix) {
                        azureLauncher.copyFileToRemote(
                                this,
                                new ByteArrayInputStream(terminateScript.getBytes(StandardCharsets.UTF_8)),
                                REMOTE_TERMINATE_FILE_NAME);
                    } else {
                        azureLauncher.copyFileToRemote(this,
                                new ByteArrayInputStream(terminateScript.getBytes(StandardCharsets.UTF_8)),
                                REMOTE_TERMINATE_FILE_NAME_WINDOWS);
                    }
                    // Execute termination script
                    // Make sure to change file permission for execute if needed.

                    if (isUnix) {
                        command = "sh " + REMOTE_TERMINATE_FILE_NAME;
                    } else {
                        command = "powershell " + REMOTE_TERMINATE_FILE_NAME_WINDOWS;
                    }

                    int exitStatus = azureLauncher.executeRemoteCommand(
                            this,
                            command,
                            terminateStream,
                            isUnix,
                            executeInitScriptAsRoot);
                    if (exitStatus != 0) {
                        LOGGER.log(Level.SEVERE,
                                "Terminate script failed: exit code={0} ", exitStatus);
                    } else {
                        LOGGER.fine("Terminate script was executed successfully");
                    }
                } else {
                    LOGGER.log(Level.FINE, "Skipping terminate script execution.");
                }
            } catch (Exception e) {
                LOGGER.log(Level.SEVERE, "Got exception while deprovisioning", e);
            }
        }

        computer.disconnect(OfflineCause.create(reason));

        AzureVMManagementServiceDelegate.terminateVirtualMachine(this);

        LOGGER.log(Level.INFO, "{0} has been deprovisioned. Remove node ...", this.getDisplayName());
        // Adjust estimated virtual machine count.
        AzureVMCloud parentCloud = getCloud();
        if (parentCloud != null) {
            parentCloud.adjustApproximateVirtualMachineCount(-1, template);
        }

        Jenkins.get().removeNode(this);
    }

    @CheckForNull
    public AzureVMManagementServiceDelegate getServiceDelegate() {
        AzureVMCloud cloud = this.getCloud();
        if (cloud != null) {
            return cloud.getServiceDelegate();
        } else {
            return null;
        }

    }

    public boolean isVMAliveOrHealthy() throws Exception {
        AzureVMManagementServiceDelegate serviceDelegate = this.getServiceDelegate();
        if (serviceDelegate != null) {
            return serviceDelegate.isVMAliveOrHealthy(this);
        } else {
            return false;
        }
    }

    private final Object publicIPAttachLock = new Object();

    public String attachPublicIP() {
        if (!publicIP.isEmpty()) {
            return publicIP;
        }
        //attachPublicIP will try and provision a public IP or will return if one already exists
        // because of that we can just wait here until we have a public IP
        synchronized (publicIPAttachLock) {
            try {
                AzureVMCloud azureVMCloud = getCloud();
                AzureVMManagementServiceDelegate serviceDelegate = this.getServiceDelegate();
                if (azureVMCloud != null && serviceDelegate != null) {
                    serviceDelegate.attachPublicIP(this, azureVMCloud.getAzureAgentTemplate(templateName));
                }
            } catch (Exception e) {
                LOGGER.log(Level.SEVERE,
                        String.format("Error while trying to attach a public IP to %s", getNodeName()), e);
            }
            return publicIP;
        }
    }

    @Override
    public String toString() {
        return "AzureVMAgent ["
                + "\n\tcloudName=" + cloudName
                + "\n\tVMCredentialsId=" + vmCredentialsId
                + "\n\tjvmOptions=" + jvmOptions
                + "\n\tshutdownOnIdle=" + shutdownOnIdle
                + "\n\tretentionTimeInMin=" + retentionTimeInMin
                + "\n\tagentLaunchMethod=" + agentLaunchMethod
                + "\n\tinitScript=" + initScript
                + "\n\tdeploymentName=" + deploymentName
                + "\n\tosType=" + osType
                + "\n\tpublicDNSName=" + publicDNSName
                + "\n\tsshPort=" + sshPort
                + "\n\tmode=" + mode
                + "\n\ttemplateName=" + templateName
                + "\n\tcleanUpAction=" + cleanUpAction
                + "\n]";
    }

    @Nullable
    @Override
    public ProvisioningActivity.Id getId() {
        return provisioningId;
    }

    @Extension
    public static final class AzureVMAgentDescriptor extends SlaveDescriptor {

        @Override @NonNull
        public String getDisplayName() {
            return Constants.AZURE_VM_AGENT_CLOUD_DISPLAY_NAME;
        }

        @Override
        public boolean isInstantiable() {
            return false;
        }

        //abusing a bit of f:validateButton because it has nice progress
        @RequirePOST
        public FormValidation doAttachPublicIP(@QueryParameter String vmAgentName) {
            Jenkins.get().checkPermission(Computer.CONFIGURE);
            AzureVMAgent vmAgent = (AzureVMAgent) Jenkins.get().getNode(vmAgentName);
            String publicIP = "";
            if (vmAgent != null) {
                publicIP = vmAgent.attachPublicIP();
            }

            if (publicIP.isEmpty()) {
                return FormValidation.error(Messages.Azure_VM_Agent_Attach_Public_IP_Failure());
            } else {
                return FormValidation.ok(Messages.Azure_VM_Agent_Attach_Public_IP_Success() + " ( " + publicIP + " ) ");
            }
        }
    }
}
