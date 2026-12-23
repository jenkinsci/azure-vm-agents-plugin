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
import com.azure.resourcemanager.network.models.NetworkSecurityGroup;
import com.azure.resourcemanager.storage.models.SkuName;
import com.cloudbees.jenkins.plugins.sshcredentials.SSHUserPrivateKey;
import com.cloudbees.plugins.credentials.common.StandardListBoxModel;
import com.microsoft.azure.vmagent.initscript.InitScriptSource;
import com.microsoft.azure.vmagent.initscript.InlineInitScript;
import com.microsoft.azure.vmagent.util.StorageAccountNames;
import com.cloudbees.plugins.credentials.common.StandardUsernameCredentials;
import com.cloudbees.plugins.credentials.common.StandardUsernamePasswordCredentials;
import com.jcraft.jsch.OpenSSHConfig;
import com.microsoft.azure.util.AzureBaseCredentials;
import com.microsoft.azure.util.AzureCredentialUtil;
import com.microsoft.azure.vmagent.availability.AzureAvailabilityType;
import com.microsoft.azure.vmagent.availability.NoAvailabilityRequired;
import com.microsoft.azure.vmagent.builders.AdvancedImage;
import com.microsoft.azure.vmagent.builders.AdvancedImageBuilder;
import com.microsoft.azure.vmagent.builders.BuiltInImage;
import com.microsoft.azure.vmagent.builders.BuiltInImageBuilder;
import com.microsoft.azure.vmagent.exceptions.AzureCloudException;
import com.microsoft.azure.vmagent.image.AzureImage;
import com.microsoft.azure.vmagent.launcher.AzureComputerLauncher;
import com.microsoft.azure.vmagent.launcher.AzureInboundLauncher;
import com.microsoft.azure.vmagent.launcher.AzureSSHLauncher;
import com.microsoft.azure.vmagent.os.AzureOSConfiguration;
import com.microsoft.azure.vmagent.os.DomainJoin;
import com.microsoft.azure.vmagent.os.LinuxOSConfiguration;
import com.microsoft.azure.vmagent.os.WindowsOSConfiguration;
import com.microsoft.azure.vmagent.osdisk.EphemeralOSDisk;
import com.microsoft.azure.vmagent.osdisk.ManagedOSDisk;
import com.microsoft.azure.vmagent.osdisk.OSDisk;
import com.microsoft.azure.vmagent.resources.AzureStorageAccount;
import com.microsoft.azure.vmagent.resources.ExistingStorageAccount;
import com.microsoft.azure.vmagent.resources.NewStorageAccount;
import com.microsoft.azure.vmagent.scaleset.UniformScaleSet;
import com.microsoft.azure.vmagent.util.AzureClientHolder;
import com.microsoft.azure.vmagent.util.AzureUtil;
import com.microsoft.azure.vmagent.util.Constants;
import com.microsoft.azure.vmagent.util.FailureStage;
import com.microsoft.jenkins.credentials.AzureResourceManagerCache;
import edu.umd.cs.findbugs.annotations.CheckForNull;
import edu.umd.cs.findbugs.annotations.NonNull;
import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;
import hudson.Extension;
import hudson.Util;
import hudson.model.AutoCompletionCandidates;
import hudson.model.Describable;
import hudson.model.Descriptor;
import hudson.model.Label;
import hudson.model.Node;
import hudson.model.Saveable;
import hudson.model.TaskListener;
import hudson.model.labels.LabelAtom;
import hudson.security.ACL;
import hudson.slaves.Cloud;
import hudson.slaves.NodeProperty;
import hudson.slaves.NodePropertyDescriptor;
import hudson.slaves.RetentionStrategy;
import hudson.util.DescribableList;
import hudson.util.FormApply;
import hudson.util.FormValidation;
import hudson.util.ListBoxModel;
import java.io.IOException;
import java.io.Serializable;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;
import java.util.logging.Level;
import java.util.logging.Logger;
import jakarta.servlet.ServletException;
import jenkins.model.Jenkins;
import net.sf.json.JSONObject;
import org.apache.commons.lang3.StringUtils;
import org.kohsuke.accmod.Restricted;
import org.kohsuke.accmod.restrictions.DoNotUse;
import org.kohsuke.stapler.AncestorInPath;
import org.kohsuke.stapler.DataBoundConstructor;
import org.kohsuke.stapler.DataBoundSetter;
import org.kohsuke.stapler.HttpRedirect;
import org.kohsuke.stapler.HttpResponse;
import org.kohsuke.stapler.HttpResponses;
import org.kohsuke.stapler.QueryParameter;
import org.kohsuke.stapler.StaplerRequest2;
import org.kohsuke.stapler.verb.POST;

/**
 * This class defines the configuration of Azure instance templates.
 *
 * @author Suresh Nallamilli
 */
public class AzureVMAgentTemplate implements Describable<AzureVMAgentTemplate>, Serializable {
    private static final long serialVersionUID = 1574325692L;

    public static class ImageReferenceTypeClass implements Serializable {
        private String uri;
        private String id;
        private String publisher;
        private String offer;
        private String sku;
        private String version;
        private String galleryName;
        private String galleryImageDefinition;
        private String galleryImageVersion;
        private boolean galleryImageSpecialized;
        private String gallerySubscriptionId;
        private String galleryResourceGroup;
        private ImageReferenceType type;

        @DataBoundConstructor
        public ImageReferenceTypeClass(
                String uri,
                String id,
                String publisher,
                String offer,
                String sku,
                String version,
                String galleryName,
                String galleryImageDefinition,
                String galleryImageVersion,
                String gallerySubscriptionId,
                String galleryResourceGroup) {
            this.uri = uri;
            this.id = id;
            this.publisher = publisher;
            this.offer = offer;
            this.sku = sku;
            this.version = version;
            this.galleryName = galleryName;
            this.galleryImageDefinition = galleryImageDefinition;
            this.galleryImageVersion = galleryImageVersion;
            this.gallerySubscriptionId = gallerySubscriptionId;
            this.galleryResourceGroup = galleryResourceGroup;

            this.type = determineType();
        }

        private ImageReferenceTypeClass() {
            this.type = determineType();
        }

        private ImageReferenceType determineType() {
            if (Util.fixEmpty(uri) != null) {
                return ImageReferenceType.CUSTOM;
            }
            if (Util.fixEmpty(id) != null) {
                return ImageReferenceType.CUSTOM_IMAGE;
            }
            if (Util.fixEmpty(galleryName) != null) {
                return ImageReferenceType.GALLERY;
            }
            return ImageReferenceType.REFERENCE;
        }

        public ImageReferenceType getType() {
            return type;
        }

        public String getUri() {
            return uri;
        }

        public String getId() {
            return id;
        }

        public String getPublisher() {
            return publisher;
        }

        public String getOffer() {
            return offer;
        }

        public String getSku() {
            return sku;
        }

        public String getVersion() {
            return version;
        }

        public String getGalleryName() {
            return galleryName;
        }

        public String getGalleryImageDefinition() {
            return galleryImageDefinition;
        }

        public String getGalleryImageVersion() {
            return galleryImageVersion;
        }

        public boolean getGalleryImageSpecialized() {
            return galleryImageSpecialized;
        }
        @DataBoundSetter
        public void setGalleryImageSpecialized(boolean galleryImageSpecialized) {
            this.galleryImageSpecialized = galleryImageSpecialized;
        }

        public String getGallerySubscriptionId() {
            return gallerySubscriptionId;
        }

        public String getGalleryResourceGroup() {
            return galleryResourceGroup;
        }
    }

    private static final Logger LOGGER = Logger.getLogger(AzureVMAgentTemplate.class.getName());

    private static final int DEFAULT_IDLE_TERMINATION_MINUTES = 60;

    private static final String DEFAULT_JAVA_PATH = "java";

    private static final int DEFAULT_MAXIMUM_DEPLOYMENT_SIZE = 10;

    // General Configuration
    private final String templateName;

    private String templateDesc;

    private String labels;

    private final String location;

    private AzureAvailabilityType availabilityType;

    private final String virtualMachineSize;

    private String storageAccountNameReferenceType;

    private transient String storageAccountName;

    /** Read from configurations from before unmanaged disks were removed, and ignored: every disk is managed. */
    @SuppressWarnings("unused")
    private transient String diskType;

    /** Read from configurations from before the OS disk had settings of its own, and moved to osDisk. */
    @Deprecated
    private transient Boolean ephemeralOSDisk;
    @Deprecated
    private transient EphemeralOSDisk ephemeralOS;
    @Deprecated
    private transient int osDiskSize;
    @Deprecated
    private transient String osDiskStorageAccountType;

    /** The OS disk; null for a managed disk with the default settings. */
    private OSDisk osDisk;

    /**
     * The resource ID of the disk encryption set that encrypts the disks with a customer-managed key; null for
     * platform-managed keys.
     */
    private String diskEncryptionSetId;

    private boolean encryptionAtHost;

    private String newStorageAccountName;
    private String existingStorageAccountName;
    private String storageAccountType;
    private List<DataDisk> dataDisks;

    private int noOfParallelJobs;
    private Node.Mode usageMode;
    private boolean shutdownOnIdle;

    // Image Configuration
    private String imageTopLevelType;

    private ImageReferenceTypeClass imageReference;
    private String builtInImage;
    private Boolean replacedUbuntu2004; // see isReplacedUbuntu2004, kept in the copies of agents

    private boolean installGit;
    private boolean installMaven;
    private boolean installDocker;
    private boolean installQemu;

    private boolean trustedLaunch;
    private boolean bootDiagnostics; // serial log and screenshot kept in storage Azure manages
    private ConfidentialVM confidentialVM; // null for a VM that isn't confidential; takes the place of trustedLaunch

    private AzureOSConfiguration operatingSystem;

    /**
     * Version of the persisted format, used by {@link #readResolve()} to migrate older configuration.
     * <ul>
     *     <li>0: operating system specific settings stored directly on the template.</li>
     *     <li>1: operating system specific settings stored in {@link #operatingSystem}.</li>
     * </ul>
     */
    private int configVersion;

    private static final int CURRENT_CONFIG_VERSION = 1;

    // Settings from before configVersion 1, only read to migrate them to operatingSystem.
    @Deprecated
    private String osType;
    @Deprecated
    private Boolean disableWindowsUpdates;
    @Deprecated
    private AutoLogon autoLogon;
    @Deprecated
    private String domainName;
    @Deprecated
    private String domainOUPath;
    @Deprecated
    private String domainJoinCredentialsId;
    @Deprecated
    private String agentServiceCredentialsId;
    @Deprecated
    private Boolean executeInitScriptAsRoot;
    @Deprecated
    private String licenseType;

    private transient String agentLaunchMethod;

    private AzureComputerLauncher launcher;

    private transient boolean preInstallSsh;

    private transient String sshConfig;

    private String initScript; // only read, from templates saved before initScriptSource

    private String terminateScript;

    private final String credentialsId;

    private String agentWorkspace;

    private int retentionTimeInMin;

    private String virtualNetworkName;

    private String virtualNetworkResourceGroupName;

    private String subnetName;

    private boolean usePrivateIP;

    /**
     * The resource ID of a public IP prefix the public IP addresses of the agents come from; null for any.
     */
    private String publicIPPrefix;

    private boolean spotInstance;

    private boolean acceleratedNetworking;

    private String nsgName;

    private String jvmOptions;

    private String remotingOptions;

    // Indicates whether the template is disabled.
    // If disabled, will not attempt to verify or use
    private boolean templateDisabled;

    private transient String templateStatusDetails;

    private transient AzureVMCloud azureCloud;

    private transient Set<LabelAtom> labelDataSet;

    private boolean templateVerified;

    private transient ProvisionStrategy templateProvisionStrategy;

    private boolean doNotUseMachineIfInitFails;

    /**
     * Whether to leave the VMs of failed or timed out deployments in Azure, to find out what went wrong.
     */
    private boolean keepFailedDeployments;

    private InitScriptSource initScriptSource; // null for none; replaces initScript

    private boolean enableMSI;

    private boolean enableUAMI;
    private boolean useEntraIdForStorageAccount;

    private String uamiID;

    private boolean useUppercaseComputerName;

    private String javaPath;

    private RetentionStrategy<?> retentionStrategy;

    private int maximumDeploymentSize;

    private List<AzureTagPair> tags;

    private int maxVirtualMachinesLimit;

    private UniformScaleSet scaleSet; // agents are instances of it, instead of VMs the template describes

    private transient AzureComputerLauncher configuredLauncher; // the launcher set, before a built-in image's

    @SuppressFBWarnings(value = "SE_BAD_FIELD", justification = "They are serializable in practice")
    private DescribableList<NodeProperty<?>, NodePropertyDescriptor> nodeProperties =
            new DescribableList<>(Saveable.NOOP);

    /**
     * @param templateName the name of the template, also used in the names of its virtual machines
     * @param location the Azure region of the virtual machines
     * @param virtualMachineSize the size of the virtual machines
     * @param credentialsId the credentials of the virtual machines' admin user
     * @param image the image to create the virtual machines from, the default built-in image if null
     */
    @DataBoundConstructor
    public AzureVMAgentTemplate(String templateName, String location, String virtualMachineSize,
                                String credentialsId, AzureImage image) {
        this.templateName = templateName;
        this.location = location;
        this.virtualMachineSize = virtualMachineSize;
        this.credentialsId = credentialsId;
        // the defaults, as in the form
        this.availabilityType = new NoAvailabilityRequired();
        this.storageAccountType = SkuName.STANDARD_LRS.toString();
        this.storageAccountNameReferenceType = Constants.RESOURCE_GROUP_REFERENCE_TYPE_NEW;
        this.noOfParallelJobs = 1;
        this.usageMode = Node.Mode.NORMAL;
        this.launcher = new AzureSSHLauncher();
        this.retentionStrategy = new AzureVMCloudRetensionStrategy(DEFAULT_IDLE_TERMINATION_MINUTES);
        this.doNotUseMachineIfInitFails = true;
        this.javaPath = DEFAULT_JAVA_PATH;
        this.maximumDeploymentSize = DEFAULT_MAXIMUM_DEPLOYMENT_SIZE;
        this.templateStatusDetails = "";
        this.templateProvisionStrategy = new ProvisionStrategy();
        this.labelDataSet = Label.parse(null);
        this.tags = new ArrayList<>();
        this.dataDisks = new ArrayList<>();
        this.configVersion = CURRENT_CONFIG_VERSION;
        setImage(image);
        // a built-in image decides the operating system
        this.operatingSystem = Constants.OS_TYPE_WINDOWS.equals(getOsType())
                ? new WindowsOSConfiguration() : new LinuxOSConfiguration();
    }

    /**
     * @return the image, built from the fields the template stores it in
     */
    public AzureImage getImage() {
        if (isTopLevelType(Constants.IMAGE_TOP_LEVEL_BASIC)) {
            var image = new com.microsoft.azure.vmagent.image.BuiltInImage(builtInImage);
            image.setInstallGit(installGit);
            image.setInstallMaven(installMaven);
            image.setInstallDocker(installDocker);
            image.setInstallQemu(installQemu);
            return image;
        }
        return AzureImage.fromImageReference(imageReference);
    }

    @DataBoundSetter
    public void setImage(AzureImage image) {
        AzureImage value = image == null ? new com.microsoft.azure.vmagent.image.BuiltInImage(null) : image;
        this.imageReference = value.toImageReference();
        var builtIn = value instanceof com.microsoft.azure.vmagent.image.BuiltInImage b ? b : null;
        this.imageTopLevelType = builtIn != null ? Constants.IMAGE_TOP_LEVEL_BASIC : Constants.IMAGE_TOP_LEVEL_ADVANCED;
        this.builtInImage = builtIn != null ? builtIn.getName() : null;
        this.installGit = builtIn != null && builtIn.isInstallGit();
        this.installMaven = builtIn != null && builtIn.isInstallMaven();
        this.installDocker = builtIn != null && builtIn.isInstallDocker();
        this.installQemu = builtIn != null && builtIn.isInstallQemu();
        followBuiltInImage();
    }

    /**
     * A built-in image decides the operating system, and is launched over SSH.
     */
    private void followBuiltInImage() {
        if (!isTopLevelType(Constants.IMAGE_TOP_LEVEL_BASIC) || scaleSet != null) {
            return;
        }
        String imageOsType = getOsType();
        if (operatingSystem == null || !operatingSystem.getOsType().equals(imageOsType)) {
            operatingSystem = Constants.OS_TYPE_WINDOWS.equals(imageOsType)
                    ? new WindowsOSConfiguration() : new LinuxOSConfiguration();
        }
        if (!(launcher instanceof AzureSSHLauncher)) {
            launcher = new AzureSSHLauncher();
        }
    }

    /**
     * @return the storage account, built from the fields the template stores it in
     */
    public AzureStorageAccount getStorageAccount() {
        // without a type, older configuration has only the name of the account it uses
        boolean existing = StringUtils.isBlank(storageAccountNameReferenceType)
                ? StringUtils.isBlank(newStorageAccountName) && StringUtils.isNotBlank(existingStorageAccountName)
                : Constants.RESOURCE_GROUP_REFERENCE_TYPE_EXISTING.equalsIgnoreCase(storageAccountNameReferenceType);
        // a generated name is kept too, so renaming the template does not move it to another account
        AzureStorageAccount account = existing
                ? new ExistingStorageAccount(existingStorageAccountName) : new NewStorageAccount(newStorageAccountName);
        account.setUseEntraId(useEntraIdForStorageAccount);
        return account;
    }

    @DataBoundSetter
    public void setStorageAccount(AzureStorageAccount storageAccount) {
        boolean existing = storageAccount instanceof ExistingStorageAccount;
        this.storageAccountNameReferenceType = existing
                ? Constants.RESOURCE_GROUP_REFERENCE_TYPE_EXISTING : Constants.RESOURCE_GROUP_REFERENCE_TYPE_NEW;
        this.newStorageAccountName = existing || storageAccount == null ? null : storageAccount.getName();
        this.existingStorageAccountName = existing ? storageAccount.getName() : null;
        this.useEntraIdForStorageAccount = storageAccount != null && storageAccount.isUseEntraId();
        this.storageAccountName = getStorageAccountName(
                storageAccountNameReferenceType, newStorageAccountName, existingStorageAccountName);
    }

    @DataBoundSetter
    public void setTemplateDesc(String templateDesc) {
        this.templateDesc = Util.fixEmptyAndTrim(templateDesc);
    }

    @DataBoundSetter
    public void setLabels(String labels) {
        this.labels = Util.fixEmptyAndTrim(labels);
        this.labelDataSet = Label.parse(this.labels);
    }

    @DataBoundSetter
    public void setAvailabilityType(AzureAvailabilityType availabilityType) {
        this.availabilityType = availabilityType == null ? new NoAvailabilityRequired() : availabilityType;
    }

    @DataBoundSetter
    public void setStorageAccountType(String storageAccountType) {
        this.storageAccountType = StringUtils.isBlank(storageAccountType)
                ? SkuName.STANDARD_LRS.toString() : storageAccountType;
    }

    @DataBoundSetter
    public void setNoOfParallelJobs(int noOfParallelJobs) {
        this.noOfParallelJobs = Math.max(noOfParallelJobs, 1);
    }

    @DataBoundSetter
    public void setLauncher(AzureComputerLauncher launcher) {
        this.launcher = launcher == null ? new AzureSSHLauncher() : launcher;
        this.configuredLauncher = this.launcher;
        followBuiltInImage();
    }


    @DataBoundSetter
    public void setTerminateScript(String terminateScript) {
        this.terminateScript = Util.fixEmpty(terminateScript);
    }

    @DataBoundSetter
    public void setVirtualNetworkResourceGroupName(String virtualNetworkResourceGroupName) {
        this.virtualNetworkResourceGroupName = Util.fixEmptyAndTrim(virtualNetworkResourceGroupName);
    }

    @DataBoundSetter
    public void setNsgName(String nsgName) {
        this.nsgName = Util.fixEmptyAndTrim(nsgName);
    }

    @DataBoundSetter
    public void setAgentWorkspace(String agentWorkspace) {
        this.agentWorkspace = Util.fixEmptyAndTrim(agentWorkspace);
    }

    @DataBoundSetter
    public void setJvmOptions(String jvmOptions) {
        this.jvmOptions = Util.fixEmptyAndTrim(jvmOptions);
    }

    @DataBoundSetter
    public void setRetentionStrategy(RetentionStrategy<?> retentionStrategy) {
        this.retentionStrategy = retentionStrategy == null
                ? new AzureVMCloudRetensionStrategy(DEFAULT_IDLE_TERMINATION_MINUTES) : retentionStrategy;
    }

    public DescribableList<NodeProperty<?>, NodePropertyDescriptor> getNodeProperties() {
        return nodeProperties;
    }

    @DataBoundSetter
    public void setNodeProperties(List<? extends NodeProperty<?>> nodeProperties) throws IOException {
        if (nodeProperties == null) {
            this.nodeProperties = new DescribableList<>(Saveable.NOOP);
        }
        this.nodeProperties.replaceBy(nodeProperties);
    }

    public void setBuiltInImage(String builtInImage) {
        // Ubuntu 20.04 is no longer offered
        this.builtInImage = Constants.UBUNTU_2004_LTS.equals(builtInImage) ? Constants.UBUNTU_2204_LTS : builtInImage;
        replacedUbuntu2004 = null;
    }

    /** Whether this was saved with Ubuntu 20.04, by an agent created with it, so that the pool replaces the agent. */
    public boolean isReplacedUbuntu2004() {
        return Boolean.TRUE.equals(replacedUbuntu2004);
    }

    public @NonNull String getUrl() {
        return "template/" + Util.rawEncode(templateName) + "/";
    }

    @CheckForNull public UniformScaleSet getScaleSet() {
        return scaleSet;
    }

    /** The scale set has the image, so a built-in image, which is not used, does not decide the launcher. */
    @DataBoundSetter public void setScaleSet(UniformScaleSet scaleSet) {
        this.scaleSet = scaleSet;
        if (scaleSet != null && configuredLauncher != null) {
            launcher = configuredLauncher;
        }
    }

    public int getMaxVirtualMachinesLimit() {
        return maxVirtualMachinesLimit;
    }

    @DataBoundSetter
    public void setMaxVirtualMachinesLimit(int maxVirtualMachinesLimit) {
        this.maxVirtualMachinesLimit = maxVirtualMachinesLimit;
    }

    public int getEffectiveTemplateMaxVirtualMachinesLimit() {
        return maxVirtualMachinesLimit > 0 ? maxVirtualMachinesLimit : Integer.MAX_VALUE;
    }

    public int getEffectiveMaxVirtualMachinesLimit(int cloudMaxVMs) {
        int effectiveCloudMax = cloudMaxVMs > 0 ? cloudMaxVMs : Integer.MAX_VALUE;
        return Math.min(getEffectiveTemplateMaxVirtualMachinesLimit(), effectiveCloudMax);
    }

    public boolean isUseEntraIdForStorageAccount() {
        return useEntraIdForStorageAccount;
    }

    public void setUseEntraIdForStorageAccount(boolean useEntraIdForStorageAccount) {
        this.useEntraIdForStorageAccount = useEntraIdForStorageAccount;
    }

    public String getJavaPath() {
        return javaPath;
    }

    @DataBoundSetter
    public void setJavaPath(String javaPath) {
        this.javaPath = javaPath;
    }

    public String getRemotingOptions() {
        return remotingOptions;
    }

    @DataBoundSetter
    public void setRemotingOptions(String remotingOptions) {
        this.remotingOptions = remotingOptions;
    }

    public boolean isSpotInstance() {
        return spotInstance;
    }

    @DataBoundSetter
    public void setSpotInstance(boolean spotInstance) {
        this.spotInstance = spotInstance;
    }

    public boolean isTrustedLaunch() {
        return trustedLaunch;
    }

    @DataBoundSetter
    public void setTrustedLaunch(boolean trustedLaunch) {
        this.trustedLaunch = trustedLaunch;
    }

    public boolean isBootDiagnostics() {
        return bootDiagnostics;
    }

    @DataBoundSetter public void setBootDiagnostics(boolean bootDiagnostics) {
        this.bootDiagnostics = bootDiagnostics;
    }

    @CheckForNull public ConfidentialVM getConfidentialVM() {
        return confidentialVM;
    }

    @DataBoundSetter public void setConfidentialVM(ConfidentialVM confidentialVM) {
        this.confidentialVM = confidentialVM;
    }

    /**
     * The operating system specific settings, as configured.
     * The settings that apply are those of {@link #getOsType()}, see {@link #getWindowsConfiguration()} and
     * {@link #getLinuxConfiguration()}.
     */
    public AzureOSConfiguration getOperatingSystem() {
        return operatingSystem;
    }

    @DataBoundSetter
    public void setOperatingSystem(AzureOSConfiguration operatingSystem) {
        this.operatingSystem = operatingSystem == null ? new LinuxOSConfiguration() : operatingSystem;
        followBuiltInImage();
    }

    /** @return the Windows settings if the agents run Windows, otherwise {@code null}. */
    public WindowsOSConfiguration getWindowsConfiguration() {
        return getEffectiveOperatingSystem() instanceof WindowsOSConfiguration w ? w : null;
    }

    /** @return the Linux settings if the agents run Linux, otherwise {@code null}. */
    public LinuxOSConfiguration getLinuxConfiguration() {
        return getEffectiveOperatingSystem() instanceof LinuxOSConfiguration l ? l : null;
    }

    /**
     * @return the configured operating system settings if they are for the operating system the agents run,
     * which for a built-in image is decided by the image, otherwise {@code null}.
     */
    private AzureOSConfiguration getEffectiveOperatingSystem() {
        return operatingSystem != null && operatingSystem.getOsType().equals(getOsType()) ? operatingSystem : null;
    }

    public String getDomainName() {
        WindowsOSConfiguration windows = getWindowsConfiguration();
        return windows == null || windows.getDomainJoin() == null ? null : windows.getDomainJoin().getDomainName();
    }

    public String getDomainOUPath() {
        WindowsOSConfiguration windows = getWindowsConfiguration();
        return windows == null || windows.getDomainJoin() == null ? null : windows.getDomainJoin().getOuPath();
    }

    public String getDomainJoinCredentialsId() {
        WindowsOSConfiguration windows = getWindowsConfiguration();
        return windows == null || windows.getDomainJoin() == null ? null : windows.getDomainJoin().getCredentialsId();
    }

    /** @return the credentials, only used for a custom Windows image launched inbound, which the form shows it for. */
    public String getAgentServiceCredentialsId() {
        WindowsOSConfiguration windows = getWindowsConfiguration();
        return windows == null || isTopLevelType(Constants.IMAGE_TOP_LEVEL_BASIC)
                || !(getLauncher() instanceof AzureInboundLauncher)
                ? null : windows.getAgentServiceCredentialsId();
    }

    /** Whether OpenSSH should be installed on a Windows VM when it is launched over SSH. */
    public boolean isPreInstallSsh() {
        WindowsOSConfiguration windows = getWindowsConfiguration();
        return windows != null && windows.isPreInstallSsh();
    }

    public boolean isAcceleratedNetworking() {
        return acceleratedNetworking;
    }

    @DataBoundSetter
    public void setAcceleratedNetworking(boolean acceleratedNetworking) {
        this.acceleratedNetworking = acceleratedNetworking;
    }

    public List<AzureTagPair> getTags() {
        return tags;
    }

    @DataBoundSetter
    public void setTags(List<AzureTagPair> tags) {
        this.tags = tags;
    }

    public static Map<String, Object> getTemplateProperties(AzureVMAgentTemplate template) {
        Map<String, Object> templateProperties = new HashMap<>();
        String builtInImage = template.getBuiltInImage();
        Map<String, String> defaultProperties =
                BuiltInImages.PROPERTIES.get(builtInImage);
        boolean isBasic = template.isTopLevelType(Constants.IMAGE_TOP_LEVEL_BASIC);

        templateProperties.put("imageId",
                isBasic ? defaultProperties.get(Constants.DEFAULT_IMAGE_ID)
                        : template.getImageReference().getId());
        templateProperties.put("imagePublisher",
                isBasic ? defaultProperties.get(Constants.DEFAULT_IMAGE_PUBLISHER)
                        : template.getImageReference().getPublisher());
        templateProperties.put("imageOffer",
                isBasic ? defaultProperties.get(Constants.DEFAULT_IMAGE_OFFER)
                        : template.getImageReference().getOffer());
        templateProperties.put("imageSku",
                isBasic ? defaultProperties.get(Constants.DEFAULT_IMAGE_SKU) : template.getImageReference().getSku());
        templateProperties.put("imageVersion",
                isBasic ? defaultProperties.get(Constants.DEFAULT_IMAGE_VERSION)
                        : template.getImageReference().getVersion());
        templateProperties.put("galleryName",
                isBasic ? defaultProperties.get(Constants.DEFAULT_GALLERY_NAME)
                        : template.getImageReference().getGalleryName());
        templateProperties.put("galleryImageDefinition",
                isBasic ? defaultProperties.get(Constants.DEFAULT_GALLERY_IMAGE_DEFINITION)
                        : template.getImageReference().getGalleryImageDefinition());
        templateProperties.put("galleryImageVersion",
                isBasic ? defaultProperties.get(Constants.DEFAULT_GALLERY_IMAGE_VERSION)
                        : template.getImageReference().getGalleryImageVersion());
        templateProperties.put("gallerySubscriptionId",
                isBasic ? defaultProperties.get(Constants.DEFAULT_GALLERY_SUBSCRIPTION_ID)
                        : template.getImageReference().getGallerySubscriptionId());
        templateProperties.put("galleryResourceGroup",
                isBasic ? defaultProperties.get(Constants.DEFAULT_GALLERY_RESOURCE_GROUP)
                        : template.getImageReference().getGalleryResourceGroup());
        templateProperties.put("osType", template.getOsType());
        var launcher = template.getLauncher() == null ? new AzureSSHLauncher() : template.getLauncher();
        boolean isSSH = launcher instanceof AzureSSHLauncher;
        String agentLaunchMethod = isSSH ? Constants.LAUNCH_METHOD_SSH : Constants.LAUNCH_METHOD_JNLP;
        templateProperties.put("agentLaunchMethod",
                isBasic ? defaultProperties.get(Constants.DEFAULT_LAUNCH_METHOD) : agentLaunchMethod);
        if (isSSH) {
            templateProperties.put("sshConfig",
                    isBasic ? "" : ((AzureSSHLauncher) launcher).getSshConfig());
        }
        templateProperties.put("initScript",
                isBasic ? getBasicInitScript(template, template.getInlineInitScript())
                        : template.getInlineInitScript());
        templateProperties.put("terminateScript", template.getTerminateScript());
        templateProperties.put("virtualNetworkName", template.getVirtualNetworkName());
        templateProperties.put("virtualNetworkResourceGroupName", template.getVirtualNetworkResourceGroupName());
        templateProperties.put("subnetName", template.getSubnetName());
        templateProperties.put("usePrivateIP", template.getUsePrivateIP());
        templateProperties.put("nsgName", template.getNsgName());
        // Settings below apply to built-in images too.
        // Templates saved before they did are migrated in readResolve to keep their behaviour.
        templateProperties.put("jvmOptions", template.getJvmOptions());
        templateProperties.put("noOfParallelJobs", template.getNoOfParallelJobs());
        templateProperties.put("templateDisabled", template.isTemplateDisabled());
        templateProperties.put("executeInitScriptAsRoot", template.getExecuteInitScriptAsRoot());
        templateProperties.put("doNotUseMachineIfInitFails", template.getDoNotUseMachineIfInitFails());
        templateProperties.put("enableMSI", template.isEnableMSI());
        templateProperties.put("enableUAMI", template.isEnableUAMI());
        templateProperties.put("ephemeralOSDisk", template.hasEphemeralOSDisk());
        templateProperties.put("encryptionAtHost", template.isEncryptionAtHost());
        templateProperties.put("uamiID", template.getUamiID());
        templateProperties.put("disableWindowsUpdates", template.isDisableWindowsUpdates());

        return templateProperties;
    }

    public static String getBasicInitScript(AzureVMAgentTemplate template, String userScript) {
        StringBuilder stringBuilder = new StringBuilder();
        try {
            String builtInImage = template.getBuiltInImage();
            stringBuilder.append(
                    BuiltInImages.TOOL_SCRIPTS
                            .get(builtInImage).get(Constants.INSTALL_JAVA));
            if (template.isInstallMaven()) {
                stringBuilder.append(getSeparator(template.getOsType()));
                stringBuilder.append(
                        BuiltInImages.TOOL_SCRIPTS
                                .get(builtInImage).get(Constants.INSTALL_MAVEN));
            }
            if (template.isInstallQemu()) {
                stringBuilder.append(getSeparator(template.getOsType()));
                stringBuilder.append(
                        BuiltInImages.TOOL_SCRIPTS
                                .get(builtInImage).get(Constants.INSTALL_QEMU));
            }
            if (template.isInstallGit()) {
                stringBuilder.append(getSeparator(template.getOsType()));
                stringBuilder.append(
                        BuiltInImages.TOOL_SCRIPTS
                                .get(builtInImage).get(Constants.INSTALL_GIT));
            }
            if (builtInImage.startsWith("Ubuntu") && template.isInstallDocker()) {
                stringBuilder.append(getSeparator(template.getOsType()));
                stringBuilder.append(
                        BuiltInImages.TOOL_SCRIPTS
                                .get(builtInImage).get(Constants.INSTALL_DOCKER)
                                .replace("${ADMIN}",
                                        template.getVMCredentials().getUsername()));
            }

            if (Util.fixEmpty(userScript) != null) {
                stringBuilder.append(getSeparator(template.getOsType()));
                stringBuilder.append(userScript);
            }
            return stringBuilder.toString();
        } catch (Exception e) {
            LOGGER.log(Level.WARNING,
                    "AzureVMTemplate: getBasicInitScript: Get pre-installed tools script {0} failed.",
                    e);
            return stringBuilder.toString();
        }
    }

    public static String getSeparator(String osType) {
        if (osType.equals(Constants.OS_TYPE_WINDOWS)) {
            return "\r\n";
        } else {
            return "\n";
        }
    }

    public boolean isTopLevelType(String type) {
        if (this.imageTopLevelType == null && type.equals(Constants.IMAGE_TOP_LEVEL_BASIC)) {
            return true;
        }
        return type != null && type.equalsIgnoreCase(this.imageTopLevelType);
    }

    @SuppressWarnings("ConstantConditions") // fields are assigned by xstream
    private Object readResolve() {
        labelDataSet = Label.parse(labels);
        if (initScript != null) {
            setInitScript(new InlineInitScript(initScript));
            initScript = null;
        }
        if (osDisk == null) {
            boolean ephemeral = ephemeralOS != null || Boolean.TRUE.equals(ephemeralOSDisk);
            osDisk = OSDisk.of(ephemeral ? Objects.requireNonNullElseGet(ephemeralOS, EphemeralOSDisk::new) : null,
                    osDiskSize, osDiskStorageAccountType);
        }
        templateProvisionStrategy = new ProvisionStrategy();

        if (StringUtils.isBlank(storageAccountType)) {
            storageAccountType = SkuName.STANDARD_LRS.toString();
        }

        if (nodeProperties == null) {
            nodeProperties = new DescribableList<>(Saveable.NOOP);
        }

        if (StringUtils.isNotBlank(agentLaunchMethod)) {
            if (agentLaunchMethod.equalsIgnoreCase(Constants.LAUNCH_METHOD_SSH)) {
                AzureSSHLauncher azureSSHLauncher = new AzureSSHLauncher();

                if (StringUtils.isNotBlank(sshConfig)) {
                    azureSSHLauncher.setSshConfig(sshConfig);
                }
                if (preInstallSsh) {
                    azureSSHLauncher.setPreInstallSsh(preInstallSsh);
                }
                launcher = azureSSHLauncher;

            } else if (agentLaunchMethod.equalsIgnoreCase(Constants.LAUNCH_METHOD_JNLP)) {
                launcher = new AzureInboundLauncher();
            }
            agentLaunchMethod = null;
        }

        if (StringUtils.isBlank(newStorageAccountName) && StringUtils.isBlank(existingStorageAccountName)
                && StringUtils.isNotBlank(storageAccountName)) {
            newStorageAccountName = storageAccountName;
            storageAccountNameReferenceType = "new";
        }
        storageAccountName = getStorageAccountName(
                storageAccountNameReferenceType, newStorageAccountName, existingStorageAccountName);

        if (retentionStrategy == null) {
            retentionStrategy = new AzureVMCloudRetensionStrategy(0);
        }

        if (imageReference == null) {
            imageReference = new ImageReferenceTypeClass();
        }

        if (availabilityType == null) {
            availabilityType = new NoAvailabilityRequired();
        }

        if (imageReference.type == null) {
            imageReference.type = imageReference.determineType();
        }

        if (tags == null) {
            this.tags = new ArrayList<>();
        }

        if (StringUtils.isBlank(imageTopLevelType)) {
            if (imageReference != null && (StringUtils.isNotBlank(imageReference.getUri())
                    || StringUtils.isNotBlank(imageReference.getId())
                    || StringUtils.isNotBlank(imageReference.getOffer())
                    || StringUtils.isNotBlank(imageReference.getSku())
                    || StringUtils.isNotBlank(imageReference.getPublisher()))) {
                imageTopLevelType = Constants.IMAGE_TOP_LEVEL_ADVANCED;
            } else {
                imageTopLevelType = Constants.IMAGE_TOP_LEVEL_BASIC;
            }
            builtInImage = Constants.WINDOWS_SERVER_2016;
        }
        boolean ubuntu2004 = isReplacedUbuntu2004() || Constants.UBUNTU_2004_LTS.equals(builtInImage)
                && isTopLevelType(Constants.IMAGE_TOP_LEVEL_BASIC);
        setBuiltInImage(builtInImage);
        replacedUbuntu2004 = ubuntu2004 ? Boolean.TRUE : null;

        if (configVersion < 1) {
            migrateToOperatingSystemConfiguration();
        }
        if (operatingSystem == null) {
            operatingSystem = new LinuxOSConfiguration();
        }

        return this;
    }

    /**
     * Moves the operating system specific settings into {@link #operatingSystem}, and keeps the behaviour of
     * built-in images, which used to ignore some settings that now apply to them.
     */
    @SuppressWarnings("deprecation")
    private void migrateToOperatingSystemConfiguration() {
        boolean basic = isTopLevelType(Constants.IMAGE_TOP_LEVEL_BASIC);
        String legacyOsType = basic ? getBuiltInImageOsType() : osType;
        if (Constants.OS_TYPE_WINDOWS.equals(legacyOsType)) {
            WindowsOSConfiguration windows = new WindowsOSConfiguration();
            windows.setDisableWindowsUpdates(Boolean.TRUE.equals(disableWindowsUpdates));
            windows.setAutoLogon(autoLogon);
            if (Util.fixEmptyAndTrim(domainName) != null) {
                DomainJoin domainJoin = new DomainJoin(domainName, domainJoinCredentialsId);
                domainJoin.setOuPath(domainOUPath);
                windows.setDomainJoin(domainJoin);
            }
            windows.setAgentServiceCredentialsId(agentServiceCredentialsId);
            windows.setLicenseType(licenseType);
            windows.setPreInstallSsh(launcher instanceof AzureSSHLauncher ssh && ssh.isPreInstallSsh());
            operatingSystem = windows;
        } else {
            LinuxOSConfiguration linux = new LinuxOSConfiguration();
            // built-in images always ran the init script as root
            linux.setExecuteInitScriptAsRoot(basic || Boolean.TRUE.equals(executeInitScriptAsRoot));
            linux.setLicenseType(licenseType);
            operatingSystem = linux;
        }

        if (basic) {
            // built-in images ignored these settings; managed identity was always applied by the deployment
            noOfParallelJobs = 1;
            jvmOptions = null;
            doNotUseMachineIfInitFails = true;
        }
        if (launcher instanceof AzureSSHLauncher ssh) {
            // now a Windows setting
            ssh.setPreInstallSsh(false);
        }

        osType = null;
        disableWindowsUpdates = null;
        autoLogon = null;
        domainName = null;
        domainOUPath = null;
        domainJoinCredentialsId = null;
        agentServiceCredentialsId = null;
        executeInitScriptAsRoot = null;
        licenseType = null;
        configVersion = CURRENT_CONFIG_VERSION;
    }

    private String getBuiltInImageOsType() {
        Map<String, String> defaults = builtInImage == null
                ? null : BuiltInImages.PROPERTIES.get(builtInImage);
        return defaults == null ? null : defaults.get(Constants.DEFAULT_OS_TYPE);
    }

    public String getLabels() {
        return labels;
    }

    public String getLocation() {
        return location;
    }

    public String getVirtualMachineSize() {
        return virtualMachineSize;
    }

    public String getStorageAccountType() {
        return StringUtils.isBlank(storageAccountType) ? SkuName.STANDARD_LRS.toString() : storageAccountType;
    }

    @CheckForNull
    public OSDisk getOsDisk() {
        return osDisk;
    }

    @DataBoundSetter
    public void setOsDisk(OSDisk osDisk) {
        this.osDisk = osDisk;
    }

    /**
     * @return the type of a managed OS disk, null to use the storage account type, see
     *         {@link #getEffectiveOsDiskStorageAccountType()}
     */
    @CheckForNull
    public String getOsDiskStorageAccountType() {
        return osDisk instanceof ManagedOSDisk managed ? managed.getStorageAccountType() : null;
    }

    public String getEffectiveOsDiskStorageAccountType() {
        return StringUtils.defaultIfBlank(getOsDiskStorageAccountType(), getStorageAccountType());
    }

    /**
     * @return the size of the OS disk in GB, 0 for the image's size
     */
    public int getOsDiskSize() {
        return osDisk == null ? 0 : osDisk.getSize();
    }

    public List<DataDisk> getDataDisks() {
        return this.dataDisks;
    }

    @DataBoundSetter
    public void setDataDisks(List<DataDisk> dataDisks) {
        this.dataDisks = dataDisks;
    }

    public String getStorageAccountName() {
        return storageAccountName;
    }

    public static String getStorageAccountName(String type, String newName, String existingName) {
        //type maybe null in this version, so we can guess according to whether newName is blank or not
        if (StringUtils.isBlank(type) && StringUtils.isNotBlank(newName)
                || StringUtils.isNotBlank(type) && type.equalsIgnoreCase("new")) {
            return newName;
        }
        return existingName;
    }

    /**
     * @return whether the OS disk is ephemeral
     */
    public boolean hasEphemeralOSDisk() {
        return osDisk instanceof EphemeralOSDisk;
    }

    @CheckForNull
    public EphemeralOSDisk getEphemeralOSDisk() {
        return osDisk instanceof EphemeralOSDisk ephemeral ? ephemeral : null;
    }

    @CheckForNull
    public String getDiskEncryptionSetId() {
        return diskEncryptionSetId;
    }

    @DataBoundSetter
    public void setDiskEncryptionSetId(String diskEncryptionSetId) {
        this.diskEncryptionSetId = Util.fixEmptyAndTrim(diskEncryptionSetId);
    }

    public boolean isEncryptionAtHost() {
        return encryptionAtHost;
    }

    @DataBoundSetter
    public void setEncryptionAtHost(boolean encryptionAtHost) {
        this.encryptionAtHost = encryptionAtHost;
    }

    public boolean isDisableWindowsUpdates() {
        WindowsOSConfiguration windows = getWindowsConfiguration();
        return windows != null && windows.isDisableWindowsUpdates();
    }

    public AutoLogon getAutoLogon() {
        WindowsOSConfiguration windows = getWindowsConfiguration();
        return windows == null ? null : windows.getAutoLogon();
    }

    public boolean isAutoLogonEnabled() {
        return getAutoLogon() != null;
    }

    public String getStorageAccountNameReferenceType() {
        return storageAccountNameReferenceType;
    }

    public String getNewStorageAccountName() {
        return newStorageAccountName;
    }

    public String getExistingStorageAccountName() {
        return existingStorageAccountName;
    }

    public Node.Mode getUsageMode() {
        return usageMode == null ? Node.Mode.NORMAL : usageMode;
    }

    @DataBoundSetter
    public void setUsageMode(Node.Mode usageMode) {
        this.usageMode = usageMode;
    }

    @DataBoundSetter
    public void setShutdownOnIdle(boolean shutdownOnIdle) {
        this.shutdownOnIdle = shutdownOnIdle;
    }

    public boolean isShutdownOnIdle() {
        return shutdownOnIdle;
    }

    public AzureAvailabilityType getAvailabilityType() {
        return availabilityType;
    }

    public ImageReferenceTypeClass getImageReference() {
        return imageReference;
    }

    public String getImageTopLevelType() {
        return imageTopLevelType;
    }

    public String getBuiltInImage() {
        return builtInImage;
    }

    public void setInstallGit(boolean installGit) {
        this.installGit = installGit;
    }

    public void setInstallMaven(boolean installMaven) {
        this.installMaven = installMaven;
    }

    public void setInstallQemu(boolean installQemu) {
        this.installQemu = installQemu;
    }

    public void setInstallDocker(boolean installDocker) {
        this.installDocker = installDocker;
    }

    public boolean isInstallGit() {
        return installGit;
    }

    public boolean isInstallMaven() {
        return installMaven;
    }

    public boolean isInstallDocker() {
        return installDocker;
    }

    public boolean isInstallQemu() {
        return installQemu;
    }

    /**
     * @return the operating system of the agents: for a built-in image the one of the image, otherwise the
     * configured one.
     */
    public String getOsType() {
        if (isTopLevelType(Constants.IMAGE_TOP_LEVEL_BASIC)) {
            String builtInOsType = getBuiltInImageOsType();
            if (builtInOsType != null) {
                return builtInOsType;
            }
        }
        return operatingSystem == null ? Constants.OS_TYPE_LINUX : operatingSystem.getOsType();
    }

    /** @return the script kept in the template; null if it has none, or its script is fetched */
    @CheckForNull public String getInlineInitScript() {
        return initScriptSource == null ? null : initScriptSource.getInlineScript();
    }

    @CheckForNull public InitScriptSource getInitScript() {
        return initScriptSource;
    }

    @DataBoundSetter public void setInitScript(InitScriptSource source) { // an empty script is none
        this.initScriptSource = source instanceof InlineInitScript && Util.fixEmpty(source.getInlineScript()) == null
                ? null : source;
    }

    public String getTerminateScript() {
        return terminateScript;
    }

    public String getCredentialsId() {
        return credentialsId;
    }

    public StandardUsernameCredentials getVMCredentials() throws AzureCloudException {
        return AzureUtil.getCredentials(credentialsId);
    }

    public String getVirtualNetworkName() {
        return virtualNetworkName;
    }

    @DataBoundSetter
    public void setVirtualNetworkName(String virtualNetworkName) {
        this.virtualNetworkName = virtualNetworkName;
    }

    public String getVirtualNetworkResourceGroupName() {
        return this.virtualNetworkResourceGroupName;
    }

    public String getSubnetName() {
        return subnetName;
    }

    @DataBoundSetter
    public void setSubnetName(String subnetName) {
        this.subnetName = subnetName;
    }

    @DataBoundSetter
    public void setUsePrivateIP(boolean usePrivateIP) {
        this.usePrivateIP = usePrivateIP;
    }

    @CheckForNull
    public String getPublicIPPrefix() {
        return publicIPPrefix;
    }

    @DataBoundSetter
    public void setPublicIPPrefix(String publicIPPrefix) {
        this.publicIPPrefix = Util.fixEmptyAndTrim(publicIPPrefix);
    }

    public boolean getUsePrivateIP() {
        return usePrivateIP;
    }

    public String getNsgName() {
        return nsgName;
    }

    public String getAgentWorkspace() {
        return agentWorkspace;
    }

    public String getJvmOptions() {
        return jvmOptions;
    }

    public AzureVMCloud retrieveAzureCloudReference() {
        return azureCloud;
    }

    public void addAzureCloudReference(AzureVMCloud cloud) {
        azureCloud = cloud;
        if (StringUtils.isBlank(storageAccountName)) {
            storageAccountName = AzureVMAgentTemplate.generateUniqueStorageAccountName(
                    azureCloud.getResourceGroupName(), templateName);
            newStorageAccountName = storageAccountName;
            //if storageAccountNameReferenceType equals existing, we help to choose new directly
            storageAccountNameReferenceType = "new";
        }
    }

    public String getTemplateName() {
        return templateName;
    }

    public String getTemplateDesc() {
        return templateDesc;
    }

    public int getNoOfParallelJobs() {
        return noOfParallelJobs;
    }

    public ProvisionStrategy retrieveTemplateProvisionStrategy() {
        return templateProvisionStrategy;
    }

    /**
     * Returns true if this template is disabled and cannot be used, false
     * otherwise.
     *
     * @return True/false
     */
    public boolean isTemplateDisabled() {
        return this.templateDisabled;
    }

    @DataBoundSetter
    public void setTemplateDisabled(boolean templateDisabled) {
        this.templateDisabled = templateDisabled;
    }

    /**
     * Is the template set up and verified?
     *
     * @return True if the template is set up and verified, false otherwise.
     */
    public boolean isTemplateVerified() {
        return templateVerified;
    }

    /**
     * Set the template verification status.
     *
     * @param isValid True for verified + valid, false otherwise.
     */
    public void setTemplateVerified(boolean isValid) {
        templateVerified = isValid;
    }

    public String getTemplateStatusDetails() {
        return templateStatusDetails;
    }

    public void setTemplateStatusDetails(String templateStatusDetails) {
        this.templateStatusDetails = templateStatusDetails;
    }

    /**
     * @return whether the last verification or provisioning attempt failed, or Azure has no capacity for the
     *     template for now, see {@link #getTemplateStatusDetails}.
     */
    public boolean isProvisioningFailing() {
        return templateProvisionStrategy != null
                && (templateProvisionStrategy.isVerifiedFailed() || templateProvisionStrategy.isNoCapacity());
    }

    /** Clears the last failure so that agents are provisioned again without waiting for the retry interval. */
    @POST
    public HttpResponse doRetryProvisioning() {
        Jenkins.get().checkPermission(Jenkins.ADMINISTER);
        templateProvisionStrategy = new ProvisionStrategy();
        templateStatusDetails = "";
        return HttpResponses.redirectToDot();
    }

    /**
     * @return a short description of the image, for the list of templates.
     */
    public String getImageSummary() {
        if (isTopLevelType(Constants.IMAGE_TOP_LEVEL_BASIC)) {
            return builtInImage;
        }
        if (imageReference == null || imageReference.getType() == null) {
            return Messages.AzureVMAgentTemplate_CustomImage();
        }
        return switch (imageReference.getType()) {
            case REFERENCE -> StringUtils.defaultString(imageReference.getOffer()) + " "
                    + StringUtils.defaultString(imageReference.getSku());
            case GALLERY -> StringUtils.defaultString(imageReference.getGalleryImageDefinition());
            case CUSTOM_IMAGE -> Messages.AzureVMAgentTemplate_ManagedImage();
            default -> Messages.AzureVMAgentTemplate_CustomImage();
        };
    }

    public String getResourceGroupName() {
        // Allow overriding?
        return retrieveAzureCloudReference().getResourceGroupName();
    }

    public String getResourceGroupReferenceType() {
        return retrieveAzureCloudReference().getResourceGroupReferenceType();
    }

    public int getRetentionTimeInMin() {
        return retentionTimeInMin;
    }

    public boolean getExecuteInitScriptAsRoot() {
        LinuxOSConfiguration linux = getLinuxConfiguration();
        return linux != null && linux.isExecuteInitScriptAsRoot();
    }

    public boolean getDoNotUseMachineIfInitFails() {
        return doNotUseMachineIfInitFails;
    }

    @DataBoundSetter
    public void setEnableMSI(boolean enableMSI) {
        this.enableMSI = enableMSI;
    }

    public boolean isEnableMSI() {
        return enableMSI;
    }

    @DataBoundSetter
    public void setEnableUAMI(boolean enableUAMI) {
        this.enableUAMI = enableUAMI;
    }

    public boolean isEnableUAMI() {
        return enableUAMI;
    }

    @DataBoundSetter
    public void setUamiID(String uamiID) {
        this.uamiID = uamiID;
    }

    public String getUamiID() {
        return uamiID;
    }

    public boolean getUseUppercaseComputerName() {
        return useUppercaseComputerName;
    }

    @DataBoundSetter
    public void setUseUppercaseComputerName(boolean useUppercaseComputerName) {
        this.useUppercaseComputerName = useUppercaseComputerName;
    }

    public AzureComputerLauncher getLauncher() {
        return launcher;
    }

    @DataBoundSetter
    public void setDoNotUseMachineIfInitFails(boolean doNotUseMachineIfInitFails) {
        this.doNotUseMachineIfInitFails = doNotUseMachineIfInitFails;
    }

    public boolean isKeepFailedDeployments() {
        return keepFailedDeployments;
    }

    @DataBoundSetter
    public void setKeepFailedDeployments(boolean keepFailedDeployments) {
        this.keepFailedDeployments = keepFailedDeployments;
    }

    public AdvancedImage getAdvancedImageInside() {
        // a template without a launcher uses SSH
        boolean isSSH = launcher == null || launcher instanceof AzureSSHLauncher;
        String sshConfigLocal = launcher instanceof AzureSSHLauncher ssh ? ssh.getSshConfig() : null;
        return new AdvancedImageBuilder()
                .withCustomImage(imageReference.uri)
                .withCustomManagedImage(imageReference.id)
                .withGalleryImage(
                        imageReference.galleryName,
                        imageReference.galleryImageDefinition,
                        imageReference.galleryImageVersion,
                        imageReference.galleryImageSpecialized,
                        imageReference.gallerySubscriptionId,
                        imageReference.galleryResourceGroup
                )
                .withReferenceImage(
                        imageReference.publisher,
                        imageReference.offer,
                        imageReference.sku,
                        imageReference.version
                )
                .withNumberOfExecutors(String.valueOf(getNoOfParallelJobs()))
                .withOsType(getOsType())
                .withOSDiskStorageAccountType(getEffectiveOsDiskStorageAccountType())
                .withLaunchMethod(isSSH ? Constants.LAUNCH_METHOD_SSH : Constants.LAUNCH_METHOD_JNLP)
                .withPreInstallSsh(isPreInstallSsh())
                .withSshConfig(sshConfigLocal)
                .withInitScript(getInlineInitScript())
                .withVirtualNetworkName(getVirtualNetworkName())
                .withVirtualNetworkResourceGroupName(getVirtualNetworkResourceGroupName())
                .withSubnetName(getSubnetName())
                .withUsePrivateIP(getUsePrivateIP())
                .withNetworkSecurityGroupName(getNsgName())
                .withJvmOptions(getJvmOptions())
                .withDisableTemplate(isTemplateDisabled())
                .withRunScriptAsRoot(getExecuteInitScriptAsRoot())
                .withDoNotUseMachineIfInitFails(getDoNotUseMachineIfInitFails())
                .withEnableMSI(isEnableMSI())
                .withEnableUAMI(isEnableUAMI())
                .withGetUamiID(getUamiID())
                .build();
    }

    public BuiltInImage getBuiltInImageInside() {
        return new BuiltInImageBuilder().withBuiltInImageName(getBuiltInImage())
                .withInstallGit(isInstallGit())
                .withInstallDocker(isInstallDocker())
                .withInstallMaven(isInstallMaven())
                .withInstallQemu(isInstallQemu())
                .build();
    }

    @SuppressWarnings("unchecked")
    public Descriptor<AzureVMAgentTemplate> getDescriptor() {
        return DescriptorImpl.DESCRIPTOR;
    }

    public Set<LabelAtom> getLabelDataSet() {
        return labelDataSet;
    }

    public RetentionStrategy getRetentionStrategy() {
        return retentionStrategy;
    }

    public int getMaximumDeploymentSize() {
        return maximumDeploymentSize;
    }

    @DataBoundSetter
    public void setMaximumDeploymentSize(int maximumDeploymentSize) {
        this.maximumDeploymentSize = maximumDeploymentSize;
    }

    public String getLicenseType() {
        AzureOSConfiguration os = getEffectiveOperatingSystem();
        return os == null ? null : os.getLicenseType();
    }

    /**
     * Provision new agents using this template.
     *
     * @param listener       Not used
     * @param numberOfAgents Number of agents to provision
     * @return New deployment info if the provisioning was successful.
     * @throws Exception May throw if provisioning was not successful.
     */
    public AzureVMDeploymentInfo provisionAgents(TaskListener listener, int numberOfAgents) throws Exception {
        return getServiceDelegate().createDeployment(this, numberOfAgents);
    }

    private AzureVMManagementServiceDelegate getServiceDelegate() {
        return retrieveAzureCloudReference().getServiceDelegate();
    }

    /**
     * If provisioning failed, handle the status and queue the template for
     * verification.
     *
     * @param message     Failure message
     * @param failureStep Stage that failure occurred
     */
    public void handleTemplateProvisioningFailure(String message, FailureStage failureStep) {
        // Set as failed, waiting for the next interval
        templateProvisionStrategy.failure();
        // Set the details so that it's easier to see what's going on from the configuration UI.
        setTemplateStatusDetails(message);
    }

    /**
     * Verify that this template is correct and can be allocated.
     *
     * @return Empty list if this template is valid, list of errors otherwise
     * @throws Exception On Error
     */
    public List<String> verifyTemplate() throws Exception {
        if (scaleSet != null) {
            return ScaleSetAgents.verify(this, getServiceDelegate(), getResourceGroupName());
        }
        List<String> errors = getServiceDelegate().getVerifier().verifyTemplate(
                templateName,
                labels,
                location,
                virtualMachineSize,
                storageAccountName,
                storageAccountType,
                noOfParallelJobs + "",
                imageTopLevelType,
                imageReference,
                builtInImage,
                getOsType(),
                launcher,
                initScript,
                credentialsId,
                virtualNetworkName,
                virtualNetworkResourceGroupName,
                subnetName,
                (AzureVMCloudBaseRetentionStrategy) retentionStrategy,
                jvmOptions,
                getResourceGroupName(),
                true,
                usePrivateIP,
                nsgName);
        errors.addAll(DeploymentTemplate.confidentialVMProblems(this));
        return errors;
    }

    /**
     * Deletes the template.
     */
    @POST
    public HttpResponse doDoDelete(@AncestorInPath AzureVMCloud azureVMCloud) throws IOException {
        Jenkins j = Jenkins.get();
        j.checkPermission(Jenkins.ADMINISTER);
        if (azureVMCloud == null) {
            throw new IllegalStateException("Cloud could not be found");
        }
        azureVMCloud.removeTemplate(this);
        j.save();
        // take the user back.
        return new HttpRedirect("../../templates");
    }

    @POST
    public HttpResponse doConfigSubmit(StaplerRequest2 req, @AncestorInPath AzureVMCloud azureVMCloud)
            throws IOException, ServletException, Descriptor.FormException {
        Jenkins j = Jenkins.get();
        j.checkPermission(Jenkins.ADMINISTER);
        if (azureVMCloud == null) {
            throw new IllegalStateException("Cloud could not be found");
        }
        // read and checked before this template is replaced, so that a form that's refused doesn't remove it
        AzureVMAgentTemplate newTemplate = reconfigure(req, req.getSubmittedForm());
        if (StringUtils.isBlank(newTemplate.getTemplateName())) {
            throw new Descriptor.FormException("Template name is mandatory", "templateName");
        }
        if (!newTemplate.getTemplateName().equals(getTemplateName())
                && azureVMCloud.templateNameExists(newTemplate.getTemplateName())) {
            throw new Descriptor.FormException("Agent template name must be unique", "templateName");
        }
        verifyAgentService(newTemplate);

        if (!azureVMCloud.replaceTemplate(this, newTemplate)) {
            throw new Descriptor.FormException("The template was changed or renamed while it was being edited;"
                    + " open it again to edit it", "templateName");
        }
        j.save();
        // take the user back.
        return FormApply.success("../../templates");
    }

    /**
     * Refuses agent service credentials without an init script to set the service up with, when a template is saved:
     * the form's check can't tell which script source is chosen, as it's also sent the fields of the others.
     */
    static void verifyAgentService(AzureVMAgentTemplate template) throws Descriptor.FormException {
        if (template.getAgentServiceCredentialsId() != null
                && !DeploymentTemplate.usesCustomScriptExtension(template)) {
            throw new Descriptor.FormException(Messages.WindowsOSConfiguration_AgentServiceNeedsInboundScript(),
                    "agentServiceCredentialsId");
        }
    }

    private AzureVMAgentTemplate reconfigure(@NonNull final StaplerRequest2 req, JSONObject form)
            throws Descriptor.FormException {
        if (form == null) {
            return null;
        }
        return getDescriptor().newInstance(req, AzureVMCloud.applyEnabledToggle(form));
    }

    @Extension
    public static final class DescriptorImpl extends Descriptor<AzureVMAgentTemplate> {
        public static final DescriptorImpl DESCRIPTOR = new DescriptorImpl();

        @Override
        @NonNull
        public String getDisplayName() {
            return "";
        }

        public List<Descriptor<RetentionStrategy<?>>> getAzureVMRetentionStrategy() {
            List<Descriptor<RetentionStrategy<?>>> list = new ArrayList<>();
            list.add(AzureVMCloudRetensionStrategy.DESCRIPTOR);
            list.add(AzureVMCloudPoolRetentionStrategy.DESCRIPTOR);
            list.add(AzureVMCloudOnceRetentionStrategy.DESCRIPTOR);
            return list;
        }

        private static final Set<String> RECOMMENDED_IMAGES =
                Set.copyOf(AzureVMManagementServiceDelegate.COMMON_VM_SIZES);

        @POST
        public ListBoxModel doFillNsgNameItems(
                @QueryParameter("cloudName") String cloudName) {
            Jenkins.get().checkPermission(Jenkins.SYSTEM_READ);

            ListBoxModel model = new ListBoxModel();
            model.add("--- Select Network Security Group in current resource group ---", "");

            AzureVMCloud cloud = getAzureCloud(cloudName);
            if (cloud == null) {
                return model;
            }

            String azureCredentialsId = cloud.getAzureCredentialsId();
            if (StringUtils.isBlank(azureCredentialsId)) {
                return model;
            }

            String resourceGroupReferenceType = cloud.getResourceGroupReferenceType();
            String newResourceGroupName = cloud.getNewResourceGroupName();
            String existingResourceGroupName = cloud.getExistingResourceGroupName();

            try {
                AzureResourceManager azureClient = AzureResourceManagerCache.get(azureCredentialsId);
                if (azureClient == null) {
                    return model;
                }

                String resourceGroupName = AzureVMCloud.getResourceGroupName(
                        resourceGroupReferenceType, newResourceGroupName, existingResourceGroupName);
                PagedIterable<NetworkSecurityGroup> nsgs =
                        azureClient.networkSecurityGroups()
                                .listByResourceGroup(resourceGroupName);
                for (NetworkSecurityGroup nsg : nsgs) {
                    model.add(nsg.name());
                }
            } catch (Exception e) {
                LOGGER.log(Level.WARNING, "Cannot list availability set: ", e);
            }
            return model;
        }

        @POST
        public AutoCompletionCandidates doAutoCompleteVirtualMachineSize(
                @QueryParameter String cloudName,
                @QueryParameter String location,
                @QueryParameter String value) {
            Jenkins.get().checkPermission(Jenkins.SYSTEM_READ);

            String azureCredentialsId = getAzureCredentialsIdFromCloud(cloudName);

            AutoCompletionCandidates model = new AutoCompletionCandidates();
            if (StringUtils.isBlank(azureCredentialsId)) {
                return model;
            }
            Set<String> vmSizes = AzureClientHolder.getDelegate(azureCredentialsId).getVMSizes(location);
            // TODO switch to combobox when it allows customising the filtering
            // so that this actually works
            // see https://github.com/jenkinsci/design-library-plugin/issues/349
            if (StringUtils.isBlank(value)) {
                vmSizes.stream().filter(RECOMMENDED_IMAGES::contains).forEach(model::add);
            } else {
                for (String vmSize : vmSizes) {
                    if (vmSize.toLowerCase().contains(value.toLowerCase())) {
                        model.add(vmSize);
                    }
                }
            }
            return model;
        }

        @POST
        public ListBoxModel doFillCredentialsIdItems(@QueryParameter String credentialsId) {
            StandardListBoxModel model = new StandardListBoxModel();
            Jenkins context = Jenkins.get();
            if (!context.hasPermission(Jenkins.ADMINISTER)) {
                return model.includeCurrentValue(credentialsId);
            }

            return model
                    .includeAs(ACL.SYSTEM, context, SSHUserPrivateKey.class)
                    .includeAs(ACL.SYSTEM, context, StandardUsernamePasswordCredentials.class);
        }

        @SuppressWarnings("unused") // Used by jelly
        @Restricted(DoNotUse.class) // Used by jelly
        public AzureOSConfiguration getDefaultOperatingSystem() {
            return new LinuxOSConfiguration();
        }

        /**
         * @return the built-in images that run Windows, so the form can select the matching operating system.
         */
        @Restricted(DoNotUse.class) // Used by jelly
        public String getWindowsBuiltInImages() {
            return String.join(",", BuiltInImages.PROPERTIES.entrySet().stream()
                    .filter(e -> Constants.OS_TYPE_WINDOWS.equals(e.getValue().get(Constants.DEFAULT_OS_TYPE)))
                    .map(Map.Entry::getKey)
                    .sorted()
                    .toList());
        }

        public AzureAvailabilityType getDefaultAvailabilityType() {
            return new NoAvailabilityRequired();
        }

        private String getAzureCredentialsIdFromCloud(String cloudName) {
            AzureVMCloud cloud = getAzureCloud(cloudName);

            if (cloud != null) {
                return cloud.getAzureCredentialsId();
            }

            return null;
        }

        private AzureVMCloud getAzureCloud(String cloudName) {
            Cloud cloud = Jenkins.get().getCloud(cloudName);

            if (cloud instanceof AzureVMCloud) {
                return (AzureVMCloud) cloud;
            }

            return null;
        }

        @POST
        public ListBoxModel doFillLocationItems(
                @QueryParameter("cloudName") String cloudName
        ) {
            Jenkins.get().checkPermission(Jenkins.SYSTEM_READ);

            String azureCredentialsId = getAzureCredentialsIdFromCloud(cloudName);

            ListBoxModel model = new ListBoxModel();
            if (StringUtils.isBlank(azureCredentialsId)) {
                return model;
            }

            AzureBaseCredentials credential = AzureCredentialUtil.getCredential(null, azureCredentialsId);
            if (credential != null) {
                String envName = credential.getAzureEnvironmentName();
                String managementEndpoint = credential.getManagementEndpoint();
                AzureVMManagementServiceDelegate delegate = AzureClientHolder.getDelegate(azureCredentialsId);
                Set<String> locations = delegate
                        .getVirtualMachineLocations(managementEndpoint != null ? managementEndpoint : envName);
                if (locations != null) {
                    Set<String> sortedLocations = new TreeSet<>(locations);
                    for (String location : sortedLocations) {
                        model.add(location);
                    }
                }
            }

            return model;
        }

        @SuppressWarnings("unused") // Used by jelly
        @Restricted(DoNotUse.class) // Used by jelly
        public String getInboundLauncherDisplayName() {
            return Jenkins.get().getDescriptorByType(AzureInboundLauncher.DescriptorImpl.class).getDisplayName();
        }

        public AzureImage getDefaultImage() {
            return new com.microsoft.azure.vmagent.image.BuiltInImage(null);
        }

        public String getBuiltInImageDisplayName() {
            return Messages.BuiltInImage_displayName();
        }

        public AzureStorageAccount getDefaultStorageAccount() {
            return new NewStorageAccount(null);
        }

        public OSDisk getDefaultOsDisk() {
            return new ManagedOSDisk();
        }

        public AzureComputerLauncher getDefaultComputerLauncher() {
            return new AzureSSHLauncher();
        }

        @POST
        public ListBoxModel doFillStorageAccountTypeItems(@QueryParameter String virtualMachineSize) {
            ListBoxModel model = new ListBoxModel();
            model.add("--- Select Storage Account Type ---", "");

            model.add(SkuName.STANDARD_LRS.toString());

            /*As introduced in Azure Docs, the size contains 'S' supports premium storage*/
            if (virtualMachineSize.matches(".*_[a-zA-Z]([0-9]+[aAMm]?[Ss]|[Ss][0-9]+).*")) {
                model.add(SkuName.PREMIUM_LRS.toString());
            }
            return model;
        }

        @POST
        public FormValidation doCheckDiskEncryptionSetId(@QueryParameter String value) {
            if (!Jenkins.get().hasPermission(Jenkins.ADMINISTER) || Util.fixEmptyAndTrim(value) == null
                    || value.trim().matches(
                            "(?i)/subscriptions/[^/]+/resourceGroups/[^/]+/providers/Microsoft\\.Compute/"
                                    + "diskEncryptionSets/[^/]+")) {
                return FormValidation.ok();
            }
            return FormValidation.error(Messages.Disk_Encryption_Set_Invalid());
        }

        @POST
        public FormValidation doCheckPublicIPPrefix(@QueryParameter String value) {
            if (!Jenkins.get().hasPermission(Jenkins.ADMINISTER) || Util.fixEmptyAndTrim(value) == null
                    || value.trim().matches(
                            "(?i)/subscriptions/[^/]+/resourceGroups/[^/]+/providers/Microsoft\\.Network/"
                                    + "publicIPPrefixes/[^/]+")) {
                return FormValidation.ok();
            }
            return FormValidation.error(Messages.Public_IP_Prefix_Invalid());
        }

        @POST
        public ListBoxModel doFillUsageModeItems() throws IOException, ServletException {
            ListBoxModel model = new ListBoxModel();
            for (Node.Mode m : hudson.Functions.getNodeModes()) {
                model.add(m.getDescription(), m.getName());
            }
            return model;
        }

        @POST
        public FormValidation doCheckStorageAccountType(@QueryParameter String value) {
            if (!Jenkins.get().hasPermission(Jenkins.ADMINISTER)) {
                return FormValidation.ok();
            }
            if (SkuName.PREMIUM_LRS.toString().equals(value)) {
                return FormValidation.warning(Messages.Azure_GC_Template_StorageAccountType());
            }
            return FormValidation.ok();
        }

        @POST
        public FormValidation doCheckLocation(@QueryParameter String cloudName) {
            if (!Jenkins.get().hasPermission(Jenkins.ADMINISTER)) {
                return FormValidation.ok();
            }
            AzureVMCloud cloud = getAzureCloud(cloudName);
            if (cloud != null && StringUtils.isBlank(cloud.getAzureCredentialsId())) {
                return FormValidation.warning(Messages.AzureVMAgentTemplate_NoAzureCredentials());
            }
            return FormValidation.ok();
        }

        @POST
        public FormValidation doCheckSshConfig(
                @QueryParameter String value) {
            if (!Jenkins.get().hasPermission(Jenkins.ADMINISTER)) {
                return FormValidation.ok();
            }

            if (!StringUtils.isBlank(value)) {
                try {
                    OpenSSHConfig.parse(value);
                } catch (IOException e) {
                    return FormValidation.warningWithMarkup(Messages.Ssh_Config_Invalid());
                }
            }
            return FormValidation.ok();
        }

        /**
         * Check the template's name. Name must conform to restrictions on VM
         * naming
         *
         * @param value            Current name
         * @param templateDisabled Is the template disabled
         * @return The validation result
         */
        @POST
        public FormValidation doCheckTemplateName(
                @QueryParameter String value,
                @QueryParameter boolean templateDisabled) {
            if (!Jenkins.get().hasPermission(Jenkins.ADMINISTER)) {
                return FormValidation.ok();
            }

            List<FormValidation> errors = new ArrayList<>();
            // Check whether the template name is valid, and then check
            // whether it would be shortened on VM creation.

            if (StringUtils.isBlank(value)) {
                return FormValidation.ok();
            }

            if (!AzureUtil.isValidTemplateName(value)) {
                errors.add(FormValidation.error(Messages.Azure_GC_Template_Name_Not_Valid()));
            }

            if (templateDisabled) {
                errors.add(FormValidation.warning(Messages.Azure_GC_TemplateStatus_Warn_Msg()));
            }

            if (!errors.isEmpty()) {
                return FormValidation.aggregate(errors);
            }

            return FormValidation.ok();
        }

        @POST
        public FormValidation doCheckNoOfParallelJobs(@QueryParameter String value) {
            if (StringUtils.isNotBlank(value)) {
                String result = TemplateVerifier.verifyNoOfExecutors(value);

                if (result.equalsIgnoreCase(Constants.OP_SUCCESS)) {
                    return FormValidation.ok();
                } else {
                    return FormValidation.error(result);
                }
            }
            return FormValidation.ok();
        }

        @POST
        public FormValidation doCheckJvmOptions(@QueryParameter String value) {
            if (StringUtils.isNotBlank(value)) {
                if (AzureUtil.isValidJvmOption(value)) {
                    return FormValidation.ok();
                } else {
                    return FormValidation.error(Messages.Azure_GC_JVM_Option_Err());
                }
            }
            return FormValidation.ok();
        }

        // called by stapler
        public List<NodePropertyDescriptor> getNodePropertyDescriptors() {
            return NodePropertyDescriptor.for_(NodeProperty.all(), AzureVMAgent.class);
        }

        /**
         * Verifies the template as it is in the form, posted as when saving it.
         */
        @POST
        public FormValidation doVerifyConfiguration(StaplerRequest2 req) throws ServletException {
            Jenkins.get().checkPermission(Jenkins.ADMINISTER);
            JSONObject form = req.getSubmittedForm();
            AzureVMCloud cloud = getAzureCloud(form.optString("cloudName"));
            if (cloud == null) {
                return FormValidation.error("Cannot find the cloud of the template.");
            }
            AzureVMAgentTemplate template;
            try {
                template = req.bindJSON(AzureVMAgentTemplate.class, form);
            } catch (RuntimeException e) {
                return FormValidation.error(e, "The template is not valid");
            }

            String storageAccountName = template.getStorageAccountName();
            if (StringUtils.isBlank(storageAccountName)) {
                storageAccountName = generateUniqueStorageAccountName(
                        cloud.getResourceGroupName(), template.getTemplateName());
            }

            LOGGER.log(Level.FINE, "Verifying template {0} of cloud {1}",
                    new Object[]{template.getTemplateName(), cloud.getCloudName()});

            AzureVMManagementServiceDelegate delegate = AzureClientHolder.getDelegate(cloud.getAzureCredentialsId());
            if (delegate == null) {
                return FormValidation.error("Azure credentials are not configured or are invalid.");
            }

            String result = delegate.getVerifier().verifyConfiguration(cloud.getResourceGroupName(),
                    Constants.RESOURCE_GROUP_REFERENCE_TYPE_EXISTING.equals(cloud.getResourceGroupReferenceType()),
                    String.valueOf(cloud.getDeploymentTimeout()));
            if (!result.equals(Constants.OP_SUCCESS)) {
                return FormValidation.error(result);
            }

            // the storage and identity settings aren't used for a scale set's agents
            if (template.getScaleSet() != null) {
                return ScaleSetAgents.verifyForm(template, delegate, cloud.getResourceGroupName());
            }
            if (template.isUseEntraIdForStorageAccount() && StringUtils.isBlank(template.getUamiID())) {
                return FormValidation.error(Messages.AzureVMAgentTemplate_EntraIdNeedsUami());
            }

            final List<String> errors = delegate.getVerifier().verifyTemplate(
                    template.getTemplateName(),
                    template.getLabels(),
                    template.getLocation(),
                    template.getVirtualMachineSize(),
                    storageAccountName,
                    template.getStorageAccountType(),
                    String.valueOf(template.getNoOfParallelJobs()),
                    template.getImageTopLevelType(),
                    template.getImageReference(),
                    template.getBuiltInImage(),
                    template.getOsType(),
                    template.getLauncher(),
                    template.getInlineInitScript(),
                    template.getCredentialsId(),
                    template.getVirtualNetworkName(),
                    template.getVirtualNetworkResourceGroupName(),
                    template.getSubnetName(),
                    new AzureVMCloudRetensionStrategy(0),
                    template.getJvmOptions(),
                    cloud.getResourceGroupName(),
                    false,
                    template.getUsePrivateIP(),
                    template.getNsgName());
            errors.addAll(DeploymentTemplate.confidentialVMProblems(template));

            if (!errors.isEmpty()) {
                StringBuilder errorString = new StringBuilder(Messages.Azure_GC_Template_Error_List()).append("\n");
                for (int i = 0; i < errors.size(); i++) {
                    errorString.append(i + 1).append(": ").append(errors.get(i)).append("\n");
                }
                return FormValidation.error(errorString.toString());
            }
            return FormValidation.ok(Messages.Azure_Template_Config_Success());
        }

        public String getDefaultNoOfExecutors() {
            return "1";
        }
    }

    public void setVirtualMachineDetails(AzureVMAgent agent) throws Exception {
        getServiceDelegate().setVirtualMachineDetails(agent, this);
    }

    public static String generateUniqueStorageAccountName(String resourceGroupName, String templateName) {
        return StorageAccountNames.generate(resourceGroupName, templateName);
    }
}
