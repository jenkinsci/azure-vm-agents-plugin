package com.microsoft.azure.vmagent;

import com.azure.resourcemanager.compute.models.DiskCreateOption;
import com.azure.resourcemanager.compute.models.DiskCreateOptionTypes;
import com.azure.resourcemanager.compute.models.DiskDeleteOptionTypes;
import com.azure.resourcemanager.compute.models.PurchasePlan;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.microsoft.azure.vmagent.availability.AvailabilitySet;
import com.microsoft.azure.vmagent.availability.AvailabilityZone;
import com.microsoft.azure.vmagent.availability.AzureAvailabilityType;
import com.microsoft.azure.vmagent.availability.VirtualMachineScaleSet;
import com.microsoft.azure.vmagent.exceptions.AzureCloudException;
import com.microsoft.azure.vmagent.image.AzureImage;
import com.microsoft.azure.vmagent.image.BuiltInImage;
import com.microsoft.azure.vmagent.image.GalleryImage;
import com.microsoft.azure.vmagent.image.ManagedImage;
import com.microsoft.azure.vmagent.image.MarketplaceImage;
import com.microsoft.azure.vmagent.image.VhdImage;
import com.microsoft.azure.vmagent.osdisk.EphemeralOSDisk;
import com.microsoft.azure.vmagent.security.ConfidentialVM;
import com.microsoft.azure.vmagent.security.SecurityType;
import com.microsoft.azure.vmagent.util.Constants;
import com.microsoft.azure.vmagent.util.InitScriptFetcher;
import edu.umd.cs.findbugs.annotations.CheckForNull;
import hudson.Util;
import org.apache.commons.lang3.StringUtils;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Collections;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Builds the ARM template that deploys the virtual machines of an agent template.
 *
 * <p>The template is built from the agent template and the {@link Inputs} looked up for the deployment, without
 * Azure or Jenkins, so that every combination of settings can be tested.
 */
final class DeploymentTemplate {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private static final String VM_API_VERSION = "2024-11-01";
    private static final String DISK_API_VERSION = "2024-03-02";
    /** The highest LUN a data disk can have, on the sizes with the most data disks. */
    private static final int MAX_LUN = 63;
    // diskEncryptionSet on the OS disk of an image needs 2019-07-01 or later
    private static final String IMAGE_API_VERSION = "2024-03-01";
    private static final String EXTENSION_API_VERSION = "2020-06-01";
    private static final String NETWORK_INTERFACE_API_VERSION = "2022-07-01";
    private static final String VIRTUAL_NETWORK_API_VERSION = "2019-04-01";
    private static final String PUBLIC_IP_API_VERSION = "2024-03-01";

    private static final String VM_NAME = "[concat(variables('vmName'), copyIndex())]";
    private static final String VM_REFERENCE =
            "[concat('Microsoft.Compute/virtualMachines/', variables('vmName'), copyIndex())]";
    private static final String NIC_NAME = "concat(variables('vmName'), copyIndex(), 'NIC')";
    private static final String IP_NAME = "concat(variables('vmName'), copyIndex(), 'IPName')";
    private static final String IMAGE_NAME = "concat(variables('vmName'), 'Image')";
    private static final String DOMAIN_JOIN_REFERENCE = "[concat('Microsoft.Compute/virtualMachines/', "
            + "variables('vmName'), copyIndex(), '/extensions/joinDomain')]";
    private static final String AGENT_SECRET = "parameters('agentSecrets').secrets[copyIndex()]";

    /** Azure allows tag values of up to 256 characters. */
    private static final int MAX_TAG_VALUE_LENGTH = 255;

    private static final Pattern VARIABLE_REFERENCE = Pattern.compile("variables\\('([^']+)'\\)");

    /**
     * What a deployment needs besides the agent template that comes from Azure or Jenkins. It only lives for one
     * deployment and is never saved, the credentials are transient to make that clear.
     */
    // CHECKSTYLE:OFF a plain holder, filled in by AzureVMManagementServiceDelegate before the template is built
    static final class Inputs {
        String vmBaseName;
        int count;
        String location;
        String deploymentTag;
        String cloudName;
        /** The cloud's tags, then the template's. */
        List<AzureTagPair> tags = new ArrayList<>();
        /** The purchase plan of the image, from the marketplace or the tags of a managed or gallery image. */
        @CheckForNull
        PurchasePlan plan;
        /** The LUNs of the data disks of the image. */
        List<Integer> imageDataDiskLuns = new ArrayList<>();
        /**
         * Whether the template's data disks go after the image's, as for managed and gallery images; for a marketplace
         * image they start at LUN 0, as they did before its disks were listed, and skip the LUNs of its disks.
         */
        boolean dataDisksAfterImages = true;
        /** The id of the gallery image version to use. */
        @CheckForNull
        String galleryImageVersionId;
        @CheckForNull
        String jenkinsUrl;
        /** The secrets inbound agents connect with, one per virtual machine. */
        List<String> agentSecrets = new ArrayList<>();
        /** The init script uploaded to the storage account, for the custom script extension. */
        @CheckForNull
        String startupScriptUri;
        @CheckForNull
        String startupScriptName;
        /** The key the custom script extension reads the init script with, unless it uses a managed identity. */
        @CheckForNull
        transient String storageAccountKey;
        /** The client id of the user assigned identity the custom script extension reads the init script with. */
        @CheckForNull
        String storageIdentityClientId;
        /** The zones of the virtual machine scale set, for the public IP addresses. */
        List<String> scaleSetZones = new ArrayList<>();
        String adminUsername;
        /** The password of the admin user, or null if it logs in with a key. */
        @CheckForNull
        transient String adminPassword;
        @CheckForNull
        transient String adminPublicKey;
        @CheckForNull
        String domainJoinUsername;
        @CheckForNull
        transient String domainJoinPassword;
        @CheckForNull
        String agentServiceUsername;
        @CheckForNull
        transient String agentServicePassword;
    }
    // CHECKSTYLE:ON

    /**
     * The template and parameters of a deployment.
     */
    record Deployment(ObjectNode template, ObjectNode parameters) {
    }

    /**
     * How the virtual machine gets its operating system disk.
     */
    private enum ImageSource {
        /** A marketplace image, or a built-in one. */
        MARKETPLACE,
        /** A managed image or a gallery image version, by id. */
        IMAGE_ID,
        /** A generalized VHD, made into a managed image by the deployment. */
        VHD_TO_MANAGED_IMAGE
    }

    private final AzureVMAgentTemplate template;
    private final Inputs inputs;
    private final Map<String, Object> properties;
    private final boolean windows;
    private final boolean inboundAgent;
    private final boolean customScriptExtension;
    private final boolean specializedImage;
    private final ImageSource imageSource;

    private final ObjectNode root = MAPPER.createObjectNode();
    private final ObjectNode parameters;
    private final ObjectNode variables;
    private final ArrayNode resources;
    private final ObjectNode values = MAPPER.createObjectNode();

    private DeploymentTemplate(AzureVMAgentTemplate template, Inputs inputs) {
        this.template = template;
        this.inputs = inputs;
        this.properties = TemplateProperties.of(template);
        this.windows = isWindows(properties);
        this.inboundAgent = Constants.LAUNCH_METHOD_JNLP.equals(properties.get("agentLaunchMethod"));
        this.customScriptExtension = usesCustomScriptExtension(template, properties);
        AzureImage image = template.getImage();
        this.specializedImage = image instanceof GalleryImage gallery && gallery.isSpecialized();
        if (image instanceof VhdImage) {
            imageSource = ImageSource.VHD_TO_MANAGED_IMAGE;
        } else if (image instanceof ManagedImage || image instanceof GalleryImage) {
            imageSource = ImageSource.IMAGE_ID;
        } else {
            imageSource = ImageSource.MARKETPLACE;
        }

        root.put("$schema", "https://schema.management.azure.com/schemas/2019-04-01/deploymentTemplate.json");
        root.put("contentVersion", "2.0.0.0");
        parameters = root.putObject("parameters");
        variables = root.putObject("variables");
        resources = root.putArray("resources");
    }

    /**
     * Builds the ARM template and parameters of a deployment.
     */
    static Deployment build(AzureVMAgentTemplate template, Inputs inputs) throws AzureCloudException {
        return new DeploymentTemplate(template, inputs).build();
    }

    /**
     * Whether the agents are started by the custom script extension, rather than over SSH by Jenkins.
     */
    static boolean usesCustomScriptExtension(AzureVMAgentTemplate template) {
        return usesCustomScriptExtension(template, TemplateProperties.of(template));
    }

    /**
     * Whether the custom script extension installs an SSH server on Windows agents, for Jenkins to launch them.
     */
    static boolean preInstallsSsh(AzureVMAgentTemplate template) {
        return preInstallsSsh(template, TemplateProperties.of(template));
    }

    private static boolean isWindows(Map<String, Object> properties) {
        return Constants.OS_TYPE_WINDOWS.equals(properties.get("osType"));
    }

    private static boolean preInstallsSsh(AzureVMAgentTemplate template, Map<String, Object> properties) {
        return isWindows(properties)
                && Constants.LAUNCH_METHOD_SSH.equals(properties.get("agentLaunchMethod"))
                && (template.getImage() instanceof BuiltInImage || template.getImage() instanceof MarketplaceImage
                || template.isPreInstallSsh());
    }

    private static boolean usesCustomScriptExtension(AzureVMAgentTemplate template, Map<String, Object> properties) {
        boolean inbound = Constants.LAUNCH_METHOD_JNLP.equals(properties.get("agentLaunchMethod"));
        if (preInstallsSsh(template, properties)) {
            return true;
        }
        if (isWindows(properties)) {
            return inbound && (StringUtils.isNotBlank((String) properties.get("initScript"))
                    || InitScriptFetcher.isFetched(template));
        }
        return inbound;
    }

    private Deployment build() throws AzureCloudException {
        verifyConfidentialVM(template, inputs);
        ObjectNode count = parameters.putObject("count");
        count.put("type", "int");
        count.put("defaultValue", inputs.count);

        putVariables();
        if (imageSource == ImageSource.VHD_TO_MANAGED_IMAGE) {
            resources.add(image());
        }
        ObjectNode networkInterface = networkInterface();
        resources.add(networkInterface);
        for (ObjectNode disk : dataDiskResources()) {
            resources.add(disk);
        }
        resources.add(virtualMachine());
        if (StringUtils.isBlank((String) properties.get("virtualNetworkName"))) {
            resources.add(virtualNetwork());
            networkInterface.withArray("dependsOn")
                    .add("[concat('Microsoft.Network/virtualNetworks/', variables('virtualNetworkName'))]");
        }
        if (!usePrivateIp()) {
            resources.add(publicIpAddress());
            networkInterface.withArray("dependsOn")
                    .add("[concat('Microsoft.Network/publicIPAddresses/', variables('vmName'), copyIndex(), "
                            + "'IPName')]");
        }
        removeUnusedVariables();
        return new Deployment(root, values);
    }

    /**
     * The settings of the template that a confidential VM can't have, for verifying the template. Whether the VM
     * size and the image support confidential VMs is left to Azure.
     *
     * @return the problems, empty if there are none or the VM isn't confidential
     */
    static List<String> confidentialVMProblems(AzureVMAgentTemplate template) {
        List<String> problems = new ArrayList<>();
        if (!(template.getSecurityType() instanceof ConfidentialVM confidential)) {
            return problems;
        }
        String encryptionType = confidential.getSecurityEncryptionType();
        if (!confidential.encryptsOSDisk() && !ConfidentialVM.VM_GUEST_STATE_ONLY.equals(encryptionType)) {
            problems.add(Messages.Confidential_VM_Unknown_Encryption_Type(encryptionType));
        }
        if (template.isAcceleratedNetworking()) {
            problems.add(Messages.Confidential_VM_No_Accelerated_Networking());
        }
        if (confidential.encryptsOSDisk() && template.hasEphemeralOSDisk()) {
            problems.add(Messages.Confidential_VM_Ephemeral_OS_Disk());
        }
        if (template.getDiskEncryptionSetId() == null) {
            return problems;
        }
        // Azure only takes a customer-managed key for a confidential VM that encrypts its OS disk confidentially
        if (!confidential.encryptsOSDisk()) {
            problems.add(Messages.Confidential_VM_Disk_Encryption_Set_Needs_OS_Disk_Encryption());
        } else if (template.getDataDisks() != null && !template.getDataDisks().isEmpty()
                || template.getImage() instanceof VhdImage) {
            // and then from a disk encryption set of type ConfidentialVmEncryptedWithCustomerKey, which is for the
            // OS disk and the VM guest state only
            problems.add(Messages.Confidential_VM_Disk_Encryption_Set_OS_Disk_Only());
        }
        return problems;
    }

    /**
     * Refuses the settings a confidential VM can't have, before anything is deployed or uploaded for it.
     *
     * @param inputs the deployment's inputs, with the data disks of its image resolved
     */
    static void verifyConfidentialVM(AzureVMAgentTemplate template, Inputs inputs) throws AzureCloudException {
        List<String> problems = confidentialVMProblems(template);
        if (!problems.isEmpty()) {
            throw AzureCloudException.create(problems.get(0));
        }
        if (template.getSecurityType() instanceof ConfidentialVM confidential && confidential.encryptsOSDisk()
                && template.getDiskEncryptionSetId() != null && !inputs.imageDataDiskLuns.isEmpty()) {
            throw AzureCloudException.create(Messages.Confidential_VM_Disk_Encryption_Set_OS_Disk_Only());
        }
    }

    private boolean usePrivateIp() {
        return Boolean.TRUE.equals(properties.get("usePrivateIP"));
    }

    private void putVariables() {
        variables.put("vmName", inputs.vmBaseName);
        variables.put("location", inputs.location);
        variables.put("vmSize", template.getVirtualMachineSize());
        variables.put("jenkinsTag", Constants.AZURE_JENKINS_TAG_VALUE);
        variables.put("resourceTag", inputs.deploymentTag);
        variables.put("cloudTag", inputs.cloudName);
        variables.put("templateTag", template.getTemplateName());
        variables.put("osDiskStorageAccountType", template.getEffectiveOsDiskStorageAccountType());
        String storageAccountName = template.getStorageAccountName();
        variables.put("storageAccountName", StringUtils.isNotBlank(storageAccountName)
                ? storageAccountName : "[concat('jnk',uniqueString(resourceGroup().id))]");
        variables.put("storageAccountType", StringUtils.defaultIfBlank(template.getStorageAccountType(),
                "Standard_LRS"));

        for (String name : List.of("imageId", "imagePublisher", "imageOffer", "imageSku", "imageVersion", "osType")) {
            putIfNotBlank(name, (String) properties.get(name));
        }
        if (template.getImage() instanceof VhdImage vhd) {
            putIfNotBlank("image", vhd.getUri());
        }
        if (inputs.galleryImageVersionId != null) {
            variables.put("imageId", inputs.galleryImageVersionId);
        }

        String virtualNetworkName = (String) properties.get("virtualNetworkName");
        if (StringUtils.isNotBlank(virtualNetworkName)) {
            variables.put("virtualNetworkName", virtualNetworkName);
            variables.put("subnetName", (String) properties.get("subnetName"));
            variables.put("virtualNetworkResourceGroupName", StringUtils.defaultIfBlank(
                    (String) properties.get("virtualNetworkResourceGroupName"), template.getResourceGroupName()));
        } else {
            variables.put("virtualNetworkName", Constants.DEFAULT_VNET_NAME);
            variables.put("subnetName", Constants.DEFAULT_SUBNET_NAME);
            variables.put("virtualNetworkResourceGroupName", template.getResourceGroupName());
        }
        variables.put("vnetID", "[resourceId(variables('virtualNetworkResourceGroupName'), "
                + "'Microsoft.Network/virtualNetworks', variables('virtualNetworkName'))]");
        variables.put("subnetRef", "[concat(variables('vnetID'),'/subnets/',variables('subnetName'))]");
        putIfNotBlank("nsgName", (String) properties.get("nsgName"));
    }

    private void putIfNotBlank(String name, @CheckForNull String value) {
        if (StringUtils.isNotBlank(value)) {
            variables.put(name, value);
        }
    }

    private ObjectNode tags(boolean virtualMachine) {
        return tags(virtualMachine, false);
    }

    /**
     * @param ofOneVM whether the resource belongs to one VM, which it is then tagged with
     */
    private ObjectNode tags(boolean virtualMachine, boolean ofOneVM) {
        ObjectNode tags = MAPPER.createObjectNode();
        tags.put("JenkinsManagedTag", "[variables('jenkinsTag')]");
        tags.put("JenkinsResourceTag", "[variables('resourceTag')]");
        if (virtualMachine) {
            tags.put("JenkinsCloudTag", "[variables('cloudTag')]");
            tags.put("JenkinsTemplateTag", "[variables('templateTag')]");
        }
        for (AzureTagPair tag : inputs.tags) {
            tags.put(tag.getName(), tag.getValue());
        }
        if (ofOneVM) {
            // after the cloud's and template's tags, which can't replace it: the clean up keeps resources by it
            tags.put(Constants.AZURE_VM_NAME_TAG_NAME, VM_NAME);
        }
        return tags;
    }

    private ObjectNode resource(String type, String apiVersion, String name, boolean perVirtualMachine) {
        ObjectNode resource = MAPPER.createObjectNode();
        resource.put("type", type);
        resource.put("apiVersion", apiVersion);
        resource.put("name", name);
        resource.put("location", "[variables('location')]");
        if (perVirtualMachine) {
            ObjectNode copy = resource.putObject("copy");
            copy.put("name", "vmcopy");
            copy.put("count", "[parameters('count')]");
        }
        return resource;
    }

    private ObjectNode image() {
        ObjectNode image = resource("Microsoft.Compute/images", IMAGE_API_VERSION, "[" + IMAGE_NAME + "]", false);
        ObjectNode osDisk = image.putObject("properties").putObject("storageProfile").putObject("osDisk");
        osDisk.put("osState", "Generalized");
        osDisk.put("osType", "[variables('osType')]");
        osDisk.put("blobUri", "[variables('image')]");
        osDisk.put("storageAccountType", "[variables('storageAccountType')]");
        if (template.hasEphemeralOSDisk()) {
            osDisk.put("caching", "ReadOnly");
        }
        if (template.getDiskEncryptionSetId() != null) {
            // the image made from the VHD is a copy of the OS disk too
            osDisk.putObject("diskEncryptionSet").put("id", template.getDiskEncryptionSetId());
        }
        image.set("tags", tags(false));
        return image;
    }

    private ObjectNode networkInterface() {
        ObjectNode nic = resource("Microsoft.Network/networkInterfaces", NETWORK_INTERFACE_API_VERSION,
                "[" + NIC_NAME + "]", true);
        nic.putArray("dependsOn");
        ObjectNode nicProperties = nic.putObject("properties");
        ObjectNode ipConfiguration = nicProperties.putArray("ipConfigurations").addObject();
        ipConfiguration.put("name", "ipconfig1");
        ObjectNode ipProperties = ipConfiguration.putObject("properties");
        ipProperties.put("privateIPAllocationMethod", "Dynamic");
        ipProperties.putObject("subnet").put("id", "[variables('subnetRef')]");
        if (!usePrivateIp()) {
            ObjectNode publicIp = ipProperties.putObject("publicIPAddress");
            publicIp.put("id", "[resourceId('Microsoft.Network/publicIPAddresses', " + IP_NAME + ")]");
            publicIp.putObject("properties").put("deleteOption", "Delete");
        }
        if (template.isAcceleratedNetworking()) {
            nicProperties.put("enableAcceleratedNetworking", true);
        }
        if (variables.has("nsgName")) {
            nicProperties.putObject("networkSecurityGroup")
                    .put("id", "[resourceId('Microsoft.Network/networkSecurityGroups', variables('nsgName'))]");
        }
        nic.set("tags", tags(false, true));
        return nic;
    }

    private ObjectNode virtualNetwork() {
        ObjectNode network = resource("Microsoft.Network/virtualNetworks", VIRTUAL_NETWORK_API_VERSION,
                "[variables('virtualNetworkName')]", false);
        ObjectNode networkProperties = network.putObject("properties");
        networkProperties.putObject("addressSpace").putArray("addressPrefixes").add("10.0.0.0/16");
        ObjectNode subnet = networkProperties.putArray("subnets").addObject();
        subnet.put("name", "[variables('subnetName')]");
        subnet.putObject("properties").put("addressPrefix", "10.0.0.0/24");
        network.set("tags", tags(false));
        return network;
    }

    private ObjectNode publicIpAddress() {
        ObjectNode ip = resource("Microsoft.Network/publicIPAddresses", PUBLIC_IP_API_VERSION,
                "[" + IP_NAME + "]", true);
        ObjectNode sku = ip.putObject("sku");
        sku.put("name", "Standard");
        sku.put("tier", "Regional");
        ObjectNode ipProperties = ip.putObject("properties");
        ipProperties.put("publicIPAllocationMethod", "Static");
        ipProperties.putObject("dnsSettings").put("domainNameLabel", VM_NAME);
        if (template.getPublicIPPrefix() != null) {
            ipProperties.putObject("publicIPPrefix").put("id", template.getPublicIPPrefix());
        }
        if (!inputs.scaleSetZones.isEmpty()) {
            ArrayNode zones = ip.putArray("zones");
            inputs.scaleSetZones.forEach(zones::add);
        }
        ip.set("tags", tags(false, true));
        return ip;
    }

    private ObjectNode virtualMachine() throws AzureCloudException {
        ObjectNode vm = resource("Microsoft.Compute/virtualMachines", VM_API_VERSION, VM_NAME, true);
        ArrayNode dependsOn = vm.putArray("dependsOn");
        dependsOn.add("[concat('Microsoft.Network/networkInterfaces/', variables('vmName'), copyIndex(), 'NIC')]");
        if (imageSource == ImageSource.VHD_TO_MANAGED_IMAGE) {
            dependsOn.add("[concat('Microsoft.Compute/images/', variables('vmName'), 'Image')]");
        }
        for (int i : standaloneDataDisks()) {
            dependsOn.add(String.format("[concat('Microsoft.Compute/disks/', %s)]", dataDiskName(i)));
        }
        PurchasePlan plan = inputs.plan;
        if (plan != null) {
            ObjectNode planNode = vm.putObject("plan");
            planNode.put("name", plan.name());
            planNode.put("publisher", plan.publisher());
            planNode.put("product", plan.product());
        }
        putIdentity(vm);

        ObjectNode vmProperties = vm.putObject("properties");
        vmProperties.putObject("hardwareProfile").put("vmSize", "[variables('vmSize')]");
        if (!specializedImage) {
            vmProperties.set("osProfile", osProfile());
        } else if (windows && template.isAutoLogonEnabled()) {
            throw AzureCloudException.create("Auto-logon is not supported for specialized images");
        }
        vmProperties.set("storageProfile", storageProfile());
        if (template.getDataDisks() != null && template.getDataDisks().stream().anyMatch(DataDisk::isUltra)) {
            vmProperties.putObject("additionalCapabilities").put("ultraSSDEnabled", true);
        }
        ObjectNode networkInterface = vmProperties.putObject("networkProfile").putArray("networkInterfaces")
                .addObject();
        networkInterface.put("id", "[resourceId('Microsoft.Network/networkInterfaces', " + NIC_NAME + ")]");
        networkInterface.putObject("properties").put("deleteOption", "Delete");
        putSecurityProfile(vmProperties);
        if (template.isBootDiagnostics()) {
            // without a storage URI, Azure keeps the serial log and screenshot in storage it manages
            vmProperties.putObject("diagnosticsProfile").putObject("bootDiagnostics").put("enabled", true);
        }
        putAvailability(vm, vmProperties);
        if (template.isSpotInstance()) {
            vmProperties.put("priority", "Spot");
            vmProperties.put("evictionPolicy", "Delete");
        }
        String licenseType = template.getLicenseType();
        if (licenseType != null && !Constants.NO_LICENSE_TYPE.contains(licenseType)) {
            vmProperties.put("licenseType", licenseType);
        }

        ArrayNode extensions = MAPPER.createArrayNode();
        if (!customScriptExtension && StringUtils.isNotBlank(template.getAgentServiceCredentialsId())) {
            throw AzureCloudException.create(
                    "Agent service credentials require a Windows inbound agent with an init script");
        }
        if (customScriptExtension) {
            extensions.add(customScriptExtension());
        }
        if (StringUtils.isNotBlank(template.getDomainName())
                && StringUtils.isNotBlank(template.getDomainJoinCredentialsId())) {
            // The init script runs once the VM has joined the domain and restarted
            for (JsonNode extension : extensions) {
                ((ArrayNode) extension.get("dependsOn")).add(DOMAIN_JOIN_REFERENCE);
            }
            extensions.add(domainJoinExtension());
        }
        if (!extensions.isEmpty()) {
            vm.set("resources", extensions);
        }

        ObjectNode tags = tags(true, true);
        String imageId = imageId();
        if (imageId != null) {
            tags.put("JenkinsImageId", StringUtils.left(imageId, MAX_TAG_VALUE_LENGTH));
        }
        vm.set("tags", tags);
        return vm;
    }

    @CheckForNull
    private String imageId() {
        if (inputs.galleryImageVersionId != null) {
            return inputs.galleryImageVersionId;
        }
        Object publisher = properties.get("imagePublisher");
        if (publisher != null) {
            return publisher + "::" + properties.get("imageOffer") + "::" + properties.get("imageSku")
                    + "::" + properties.get("imageVersion");
        }
        return (String) properties.get("imageId");
    }

    /**
     * Requests a system assigned identity, a user assigned identity, or both.
     *
     * @see <a href="https://learn.microsoft.com/rest/api/compute/virtual-machines/create-or-update">the API</a>
     */
    private void putIdentity(ObjectNode vm) throws AzureCloudException {
        boolean system = template.isEnableMSI();
        verifyIdentity(template);
        String user = template.getUserAssignedIdentityId();
        if (!system && user == null) {
            return;
        }
        ObjectNode identity = vm.putObject("identity");
        if (system && user != null) {
            identity.put("type", "SystemAssigned, UserAssigned");
        } else {
            identity.put("type", system ? "SystemAssigned" : "UserAssigned");
        }
        if (user != null) {
            identity.putObject("userAssignedIdentities").putObject(user);
        }
    }

    private ObjectNode osProfile() throws AzureCloudException {
        ObjectNode osProfile = MAPPER.createObjectNode();
        osProfile.put("computerName", VM_NAME);
        defineParameter("adminUsername", "string", inputs.adminUsername);
        osProfile.put("adminUsername", "[parameters('adminUsername')]");
        if (inputs.adminPassword != null) {
            defineParameter("adminPassword", "secureString", inputs.adminPassword);
            osProfile.put("adminPassword", "[parameters('adminPassword')]");
        } else {
            if (inputs.adminPublicKey == null) {
                throw AzureCloudException.create("The VM credentials must be a username with a password or an SSH key");
            }
            if (windows && template.isAutoLogonEnabled()) {
                throw AzureCloudException.create("Auto-logon requires username/password credentials");
            }
            ObjectNode linux = osProfile.putObject("linuxConfiguration");
            linux.put("disablePasswordAuthentication", true);
            ObjectNode publicKey = linux.putObject("ssh").putArray("publicKeys").addObject();
            publicKey.put("path", "/home/" + inputs.adminUsername + "/.ssh/authorized_keys");
            publicKey.put("keyData", inputs.adminPublicKey);
        }
        if (windows && template.isDisableWindowsUpdates()) {
            ObjectNode windowsConfiguration = osProfile.putObject("windowsConfiguration");
            windowsConfiguration.put("enableAutomaticUpdates", false);
            windowsConfiguration.putObject("patchSettings").put("patchMode", "Manual");
        }
        if (windows && template.isAutoLogonEnabled() && inputs.adminPassword != null) {
            putAutoLogon(osProfile, inputs.adminPassword);
        }
        return osProfile;
    }

    /**
     * Logs the VM on automatically as the admin user. If an auto-logon script is set, it is passed as custom data,
     * which Windows saves to C:\AzureData\CustomData.bin, and run at first logon with the same arguments as the
     * init script: Jenkins URL, agent name and secret.
     */
    private void putAutoLogon(ObjectNode osProfile, String password) throws AzureCloudException {
        String script = template.getAutoLogon().getScript();
        // Windows expects the password with "Password" appended, UTF-16LE and base64 encoded
        String encodedPassword = Base64.getEncoder()
                .encodeToString((password + "Password").getBytes(StandardCharsets.UTF_16LE));
        defineParameter("windowsAutoLogonContent", "secureString", "<AutoLogon><Password><Value>"
                + encodedPassword + "</Value><PlainText>false</PlainText></Password><Enabled>true</Enabled>"
                + "<LogonCount>999</LogonCount><Username>" + Util.xmlEscape(inputs.adminUsername)
                + "</Username></AutoLogon>");

        ArrayNode unattendContent = osProfile.withObjectProperty("windowsConfiguration")
                .putArray("additionalUnattendContent");
        ObjectNode autoLogon = unattendContent.addObject();
        autoLogon.put("passName", "OobeSystem");
        autoLogon.put("componentName", "Microsoft-Windows-Shell-Setup");
        autoLogon.put("settingName", "AutoLogon");
        autoLogon.put("content", "[parameters('windowsAutoLogonContent')]");
        if (StringUtils.isBlank(script)) {
            return;
        }
        if (inputs.jenkinsUrl == null) {
            throw AzureCloudException.create("Jenkins URL must be set");
        }
        // The BOM makes Windows PowerShell read the script as UTF-8
        osProfile.put("customData", Base64.getEncoder()
                .encodeToString(("\uFEFF" + script).getBytes(StandardCharsets.UTF_8)));
        variables.put("autoLogonJenkinsServerURL", Util.xmlEscape(inputs.jenkinsUrl));
        defineAgentSecrets();
        // Copies the script out of custom data and starts it minimized, so it doesn't block the logon
        String firstLogonCommands = """
                [concat('<FirstLogonCommands><SynchronousCommand><CommandLine>\
                cmd.exe /c copy /y C:\\AzureData\\CustomData.bin %PUBLIC%\\jenkins-autologon.ps1\
                 &amp;&amp; start "Jenkins agent" /min powershell.exe -NoProfile\
                 -ExecutionPolicy Bypass -File %PUBLIC%\\jenkins-autologon.ps1\
                 "', variables('autoLogonJenkinsServerURL'), '" ', variables('vmName'), copyIndex(),\
                 ' ', parameters('agentSecrets').secrets[copyIndex()], '\
                </CommandLine><Description>Run Jenkins auto-logon script</Description>\
                <Order>1</Order></SynchronousCommand></FirstLogonCommands>')]""";
        ObjectNode firstLogon = unattendContent.addObject();
        firstLogon.put("passName", "OobeSystem");
        firstLogon.put("componentName", "Microsoft-Windows-Shell-Setup");
        firstLogon.put("settingName", "FirstLogonCommands");
        firstLogon.put("content", firstLogonCommands);
    }

    private ObjectNode storageProfile() {
        ObjectNode storageProfile = MAPPER.createObjectNode();
        switch (imageSource) {
            case MARKETPLACE -> {
                ObjectNode reference = storageProfile.putObject("imageReference");
                reference.put("publisher", "[variables('imagePublisher')]");
                reference.put("offer", "[variables('imageOffer')]");
                reference.put("sku", "[variables('imageSku')]");
                reference.put("version", "[variables('imageVersion')]");
            }
            case IMAGE_ID -> storageProfile.putObject("imageReference").put("id", "[variables('imageId')]");
            case VHD_TO_MANAGED_IMAGE -> storageProfile.putObject("imageReference")
                    .put("id", "[resourceId('Microsoft.Compute/images', " + IMAGE_NAME + ")]");
            default -> throw new IllegalStateException("Unknown image source " + imageSource);
        }

        ObjectNode osDisk = storageProfile.putObject("osDisk");
        osDisk.put("createOption", "FromImage");
        ObjectNode osManagedDisk = osDisk.putObject("managedDisk")
                .put("storageAccountType", "[variables('osDiskStorageAccountType')]");
        if (template.getSecurityType() instanceof ConfidentialVM confidential) {
            ObjectNode diskSecurity = osManagedDisk.putObject("securityProfile")
                    .put("securityEncryptionType", confidential.getSecurityEncryptionType());
            // the disk encryption set encrypts the OS disk confidentially, instead of at rest
            if (template.getDiskEncryptionSetId() != null) {
                diskSecurity.putObject("diskEncryptionSet").put("id", template.getDiskEncryptionSetId());
            }
        } else if (!template.hasEphemeralOSDisk() || template.isEncryptionAtHost()) {
            // an ephemeral OS disk is on the host, and is encrypted with a customer-managed key only with encryption
            // at host
            putDiskEncryptionSet(osManagedDisk);
        }
        if (template.hasEphemeralOSDisk()) {
            osDisk.put("caching", "ReadOnly");
            ObjectNode diffDiskSettings = osDisk.putObject("diffDiskSettings").put("option", "Local");
            EphemeralOSDisk ephemeral = template.getEphemeralOSDisk();
            if (ephemeral != null && ephemeral.getPlacement() != null) {
                diffDiskSettings.put("placement", ephemeral.getPlacement());
            }
        }
        if (template.getOsDiskSize() > 0) {
            osDisk.put("diskSizeGB", template.getOsDiskSize());
        }
        ArrayNode dataDisks = dataDisks();
        if (!dataDisks.isEmpty()) {
            storageProfile.set("dataDisks", dataDisks);
        }
        return storageProfile;
    }

    private void putDiskEncryptionSet(ObjectNode managedDisk) {
        if (template.getDiskEncryptionSetId() != null) {
            managedDisk.putObject("diskEncryptionSet").put("id", template.getDiskEncryptionSetId());
        }
    }

    /**
     * The image's own data disks, then the template's. All of them are deleted with the VM (Azure would otherwise
     * detach the image's data disks and leave them behind).
     */
    private ArrayNode dataDisks() {
        ArrayNode disks = MAPPER.createArrayNode();
        List<Integer> imageLuns = inputs.imageDataDiskLuns;
        for (int lun : imageLuns) {
            ObjectNode disk = disks.addObject();
            disk.put("lun", lun);
            disk.put("createOption", DiskCreateOptionTypes.FROM_IMAGE.toString());
            disk.put("deleteOption", DiskDeleteOptionTypes.DELETE.toString());
            if (template.getDiskEncryptionSetId() != null) {
                putDiskEncryptionSet(disk.putObject("managedDisk"));
            }
        }
        List<DataDisk> templateDisks = template.getDataDisks() == null ? List.of() : template.getDataDisks();
        // the template's disks go after the image's, as they always have, so that scripts that mount them by LUN
        // keep working; past the highest LUN Azure allows, they take the LUNs the image's leave free
        Set<Integer> usedLuns = new HashSet<>(imageLuns);
        int[] nextLun = {imageLuns.isEmpty() || !inputs.dataDisksAfterImages ? 0 : Collections.max(imageLuns) + 1};
        for (int i = 0; i < templateDisks.size(); i++) {
            DataDisk dataDisk = templateDisks.get(i);
            ObjectNode disk = disks.addObject();
            if (dataDisk.isStandalone()) {
                // created on its own, to set its performance or copy a snapshot, which a VM can't do for the disks
                // it creates
                disk.put("caching", dataDisk.getDeployedDiskCache());
                disk.put("createOption", DiskCreateOptionTypes.ATTACH.toString());
                disk.put("deleteOption", DiskDeleteOptionTypes.DELETE.toString());
                disk.put("lun", freeLun(usedLuns, nextLun));
                disk.putObject("managedDisk").put("id",
                        String.format("[resourceId('Microsoft.Compute/disks', %s)]", dataDiskName(i)));
                continue;
            }
            disk.put("name", String.format("[concat(variables('vmName'), copyIndex(), '_DataDisk%d')]", i + 1));
            disk.put("caching", dataDisk.getDeployedDiskCache());
            disk.put("createOption", DiskCreateOptionTypes.EMPTY.toString());
            disk.put("deleteOption", DiskDeleteOptionTypes.DELETE.toString());
            disk.put("diskSizeGB", dataDisk.getDiskSize());
            disk.put("lun", freeLun(usedLuns, nextLun));
            putDiskEncryptionSet(disk.putObject("managedDisk")
                    .put("storageAccountType", dataDisk.getDiskType().getSku()));
        }
        return disks;
    }

    /**
     * @return the next LUN not yet used, or once past the highest Azure allows, the lowest; now taken
     */
    private static int freeLun(Set<Integer> used, int[] next) {
        while (next[0] <= MAX_LUN) {
            int lun = next[0]++;
            if (used.add(lun)) {
                return lun;
            }
        }
        int lun = 0;
        while (!used.add(lun)) {
            lun++;
        }
        return lun;
    }

    private static String dataDiskName(int index) {
        return String.format("concat(variables('vmName'), copyIndex(), '_DataDisk%d')", index + 1);
    }

    /**
     * @return the indexes of the template's data disks created on their own and attached
     */
    private List<Integer> standaloneDataDisks() {
        List<DataDisk> disks = template.getDataDisks() == null ? List.of() : template.getDataDisks();
        List<Integer> indexes = new ArrayList<>();
        for (int i = 0; i < disks.size(); i++) {
            if (disks.get(i).isStandalone()) {
                indexes.add(i);
            }
        }
        return indexes;
    }

    /**
     * Refuses a user assigned identity without a resource ID, before anything is uploaded for the deployment or the
     * identity is looked up.
     *
     * @param template the template
     * @throws AzureCloudException when the template's identity has no resource ID
     */
    static void verifyIdentity(AzureVMAgentTemplate template) throws AzureCloudException {
        if (template.getUserAssignedIdentity() != null && template.getUserAssignedIdentityId() == null) {
            // such as from configuration as code, which the form's check doesn't cover
            throw AzureCloudException.create("The user assigned managed identity has no resource ID");
        }
    }

    /**
     * Refuses the data disks a deployment of the template can't create, before anything is uploaded for it.
     *
     * @param template the template
     * @throws AzureCloudException when the template's data disks can't be created
     */
    static void verifyDataDisks(AzureVMAgentTemplate template) throws AzureCloudException {
        new DeploymentTemplate(template, new Inputs()).verifyDataDisks();
    }

    private void verifyDataDisks() throws AzureCloudException {
        if (template.getDataDisks() != null) {
            for (DataDisk dataDisk : template.getDataDisks()) {
                // only a copy keeps the size of its source, with a size of 0: configuration as code isn't checked
                // as the form is
                if (dataDisk.getDiskSize() < 0 || dataDisk.getDiskSize() == 0 && !dataDisk.hasSource()) {
                    throw AzureCloudException.create("The size of a data disk must be greater than 0 GB, or 0 for a"
                            + " copy of a snapshot or disk to keep its size, not " + dataDisk.getDiskSize());
                }
                if (dataDisk.hasSource()) {
                    verifySource(dataDisk);
                }
            }
        }
        if (AvailabilityZone.AZURE_SELECTED.equals(vmZone())
                && standaloneDataDisks().stream().anyMatch(i -> template.getDataDisks().get(i).isZonal())) {
            // the disks are created before Azure picks the VM's zone, so they can't be put in it
            throw AzureCloudException.create("Data disks that set their IOPS or throughput, or copy a snapshot or"
                    + " disk, need the template to use a specific availability zone, not one chosen by Azure");
        }
    }

    private void verifySource(DataDisk dataDisk) throws AzureCloudException {
        String source = dataDisk.getSourceResourceId();
        if (!DataDisk.isSourceResourceId(source)) {
            // also keeps the ID from being read as a template expression
            throw AzureCloudException.create(String.format("The source of a data disk, %s, is not the resource ID of"
                    + " a snapshot or managed disk", source));
        }
        if (dataDisk.isUncached() && vmZone() == null) {
            // Azure copies a snapshot to a disk outside a zone in the background, and the VM can't attach it until
            // the copy is done
            throw AzureCloudException.create("Premium SSD v2 and Ultra data disks that copy a snapshot or disk need"
                    + " the template to use a specific availability zone");
        }
    }

    @CheckForNull
    private String vmZone() {
        return template.getAvailabilityType() instanceof AvailabilityZone zone
                && StringUtils.isNotBlank(zone.getZone()) ? zone.getZone() : null;
    }

    /**
     * The data disks created on their own and attached to the VM: Azure only sets the IOPS and throughput of a disk
     * a VM creates for scale sets, and a VM can't create a data disk from a snapshot. They are deleted with the VM.
     */
    private List<ObjectNode> dataDiskResources() throws AzureCloudException {
        List<ObjectNode> disks = new ArrayList<>();
        verifyDataDisks();
        String vmZone = vmZone();
        for (int i : standaloneDataDisks()) {
            DataDisk dataDisk = template.getDataDisks().get(i);
            ObjectNode disk = resource("Microsoft.Compute/disks", DISK_API_VERSION, "[" + dataDiskName(i) + "]",
                    true);
            disk.putObject("sku").put("name", dataDisk.getDiskType().getSku());
            // a zonal VM can only attach disks in its zone, or regional zone-redundant ones, which have no zones
            if (vmZone != null && dataDisk.isZonal()) {
                disk.putArray("zones").add(vmZone);
            }
            ObjectNode diskProperties = disk.putObject("properties");
            ObjectNode creationData = diskProperties.putObject("creationData");
            if (dataDisk.hasSource()) {
                putSource(creationData, dataDisk);
            } else {
                creationData.put("createOption", DiskCreateOptionTypes.EMPTY.toString());
            }
            // a copy takes the size of its source unless it's given a larger one
            if (!dataDisk.hasSource() || dataDisk.getDiskSize() > 0) {
                diskProperties.put("diskSizeGB", dataDisk.getDiskSize());
            }
            if (dataDisk.getDiskType().getIops() != null) {
                diskProperties.put("diskIOPSReadWrite", dataDisk.getDiskType().getIops());
            }
            if (dataDisk.getDiskType().getThroughputMBps() != null) {
                diskProperties.put("diskMBpsReadWrite", dataDisk.getDiskType().getThroughputMBps());
            }
            if (template.getDiskEncryptionSetId() != null) {
                // the type comes from the set, which can also encrypt with the platform's key
                diskProperties.putObject("encryption")
                        .put("diskEncryptionSetId", template.getDiskEncryptionSetId());
            }
            disk.set("tags", tags(false, true));
            disks.add(disk);
        }
        return disks;
    }

    private static void putSource(ObjectNode creationData, DataDisk dataDisk) {
        creationData.put("createOption", DiskCreateOption.COPY.toString());
        creationData.put("sourceResourceId", dataDisk.getSourceResourceId());
    }

    private void putSecurityProfile(ObjectNode vmProperties) {
        ObjectNode securityProfile = MAPPER.createObjectNode();
        // a standard VM has none
        SecurityType kind = template.getSecurityType();
        String securityType = kind == null ? null : kind.getAzureSecurityType();
        if (securityType != null) {
            securityProfile.put("securityType", securityType);
            ObjectNode uefi = securityProfile.putObject("uefiSettings");
            uefi.put("secureBootEnabled", true);
            uefi.put("vTpmEnabled", true);
        }
        if (template.isEncryptionAtHost()) {
            securityProfile.put("encryptionAtHost", true);
        }
        if (!securityProfile.isEmpty()) {
            vmProperties.set("securityProfile", securityProfile);
        }
    }

    private void putAvailability(ObjectNode vm, ObjectNode vmProperties) {
        AzureAvailabilityType availability = template.getAvailabilityType();
        if (availability instanceof AvailabilitySet set && set.getName() != null) {
            vmProperties.putObject("availabilitySet").put("id",
                    String.format("[resourceId('Microsoft.Compute/availabilitySets', '%s')]", set.getName()));
        } else if (availability instanceof VirtualMachineScaleSet scaleSet && scaleSet.getName() != null) {
            vmProperties.putObject("virtualMachineScaleSet").put("id", String.format(
                    "[resourceId('Microsoft.Compute/virtualMachineScaleSets', '%s')]", scaleSet.getName()));
        } else if (availability instanceof AvailabilityZone zone && StringUtils.isNotBlank(zone.getZone())) {
            if (AvailabilityZone.AZURE_SELECTED.equals(zone.getZone())) {
                vm.putObject("placement").put("zonePlacementPolicy", "Any");
            } else {
                vm.putArray("zones").add(zone.getZone());
            }
        }
    }

    private ObjectNode extension(String name) {
        ObjectNode extension = MAPPER.createObjectNode();
        extension.put("type", "extensions");
        extension.put("name", name);
        extension.put("apiVersion", EXTENSION_API_VERSION);
        extension.put("location", "[variables('location')]");
        extension.putArray("dependsOn").add(VM_REFERENCE);
        return extension;
    }

    /**
     * Downloads the init script from the storage account and runs it with the Jenkins URL, the agent's name and
     * its secret. The command is in the protected settings, as it holds the secret.
     */
    private ObjectNode customScriptExtension() throws AzureCloudException {
        if (inputs.jenkinsUrl == null) {
            throw AzureCloudException.create("Jenkins URL must be set");
        }
        variables.put("jenkinsServerURL", inputs.jenkinsUrl);
        variables.put("startupScriptURI", inputs.startupScriptUri);
        variables.put("startupScriptName", inputs.startupScriptName);
        defineAgentSecrets();

        ObjectNode extension = extension("[concat('customScript', variables('vmName'), copyIndex())]");
        ObjectNode extensionProperties = extension.putObject("properties");
        ObjectNode settings = MAPPER.createObjectNode();
        String command;
        if (windows) {
            extensionProperties.put("publisher", "Microsoft.Compute");
            extensionProperties.put("type", "CustomScriptExtension");
            extensionProperties.put("typeHandlerVersion", "1.10");
            command = "powershell.exe -ExecutionPolicy Unrestricted -File ";
        } else {
            extensionProperties.put("publisher", "Microsoft.Azure.Extensions");
            extensionProperties.put("type", "CustomScript");
            extensionProperties.put("typeHandlerVersion", "2.1");
            settings.put("skipDos2Unix", true);
            command = "bash ";
        }
        extensionProperties.put("autoUpgradeMinorVersion", true);
        settings.putArray("fileUris").add("[variables('startupScriptURI')]");
        extensionProperties.set("settings", settings);

        ObjectNode protectedSettings = extensionProperties.putObject("protectedSettings");
        protectedSettings.put("commandToExecute", "[concat('" + command + "', variables('startupScriptName'), "
                + "' ', variables('jenkinsServerURL'), ' ', variables('vmName'), copyIndex(), ' ', " + AGENT_SECRET
                + agentServiceArguments() + ")]");
        if (template.isUseEntraIdForStorageAccount()) {
            protectedSettings.putObject("managedIdentity").put("clientId", inputs.storageIdentityClientId);
        } else {
            defineParameter("storageAccountKey", "secureString", inputs.storageAccountKey);
            protectedSettings.put("storageAccountName", "[variables('storageAccountName')]");
            protectedSettings.put("storageAccountKey", "[parameters('storageAccountKey')]");
        }
        return extension;
    }

    /**
     * The arguments that make the init script run the agent as a Windows service with the agent service account,
     * if one is set.
     */
    private String agentServiceArguments() throws AzureCloudException {
        if (StringUtils.isBlank(template.getAgentServiceCredentialsId())) {
            return "";
        }
        if (!(windows && inboundAgent)) {
            throw AzureCloudException.create(
                    "Agent service credentials require a Windows inbound agent with an init script");
        }
        String username = inputs.agentServiceUsername;
        String password = inputs.agentServicePassword;
        if (username == null || password == null) {
            throw AzureCloudException.create("Agent service credentials must be username/password credentials");
        }
        // Base64 avoids quoting problems with special characters on the command line
        Base64.Encoder base64 = Base64.getEncoder();
        defineParameter("agentServiceUser", "secureString",
                base64.encodeToString(username.getBytes(StandardCharsets.UTF_8)));
        defineParameter("agentServicePassword", "secureString",
                base64.encodeToString(password.getBytes(StandardCharsets.UTF_8)));
        String arguments = ", ' ', parameters('agentServiceUser'), ' ', parameters('agentServicePassword')";
        String workspace = Util.fixEmptyAndTrim(template.getAgentWorkspace());
        if (workspace != null) {
            // Base64 output contains no quotes, so it can be an ARM string literal
            arguments += ", ' ', '" + base64.encodeToString(workspace.getBytes(StandardCharsets.UTF_8)) + "'";
        }
        return arguments;
    }

    private ObjectNode domainJoinExtension() throws AzureCloudException {
        if (!windows) {
            throw AzureCloudException.create("Domain join is only supported for Windows agents");
        }
        if (inputs.domainJoinPassword == null) {
            throw AzureCloudException.create("Domain join credentials must be username/password credentials");
        }
        defineParameter("domainJoinPassword", "secureString", inputs.domainJoinPassword);

        ObjectNode extension = extension("joinDomain");
        ObjectNode extensionProperties = extension.putObject("properties");
        extensionProperties.put("publisher", "Microsoft.Compute");
        extensionProperties.put("type", "JsonADDomainExtension");
        extensionProperties.put("typeHandlerVersion", "1.3");
        extensionProperties.put("autoUpgradeMinorVersion", true);
        ObjectNode settings = extensionProperties.putObject("settings");
        settings.put("Name", template.getDomainName());
        settings.put("User", inputs.domainJoinUsername);
        settings.put("Restart", "true");
        // 3 = NETSETUP_JOIN_DOMAIN | NETSETUP_ACCT_CREATE
        settings.put("Options", "3");
        if (StringUtils.isNotBlank(template.getDomainOUPath())) {
            settings.put("OUPath", template.getDomainOUPath());
        }
        extensionProperties.putObject("protectedSettings").put("Password", "[parameters('domainJoinPassword')]");
        return extension;
    }

    private void defineAgentSecrets() {
        if (parameters.has("agentSecrets")) {
            return;
        }
        parameters.putObject("agentSecrets").put("type", "secureObject");
        ArrayNode secrets = values.putObject("agentSecrets").putObject("value").putArray("secrets");
        inputs.agentSecrets.forEach(secrets::add);
    }

    private void defineParameter(String name, String type, @CheckForNull String value) {
        parameters.putObject(name).put("type", type);
        values.putObject(name).put("value", value);
    }

    /**
     * Removes the variables that nothing refers to, so the template only has what this deployment uses.
     */
    private void removeUnusedVariables() {
        Set<String> used = new HashSet<>();
        List<String> pending = new ArrayList<>(references(resources.toString()));
        while (!pending.isEmpty()) {
            String name = pending.remove(pending.size() - 1);
            JsonNode value = variables.get(name);
            if (used.add(name) && value != null) {
                pending.addAll(references(value.toString()));
            }
        }
        Iterator<String> names = variables.fieldNames();
        while (names.hasNext()) {
            if (!used.contains(names.next())) {
                names.remove();
            }
        }
    }

    private static List<String> references(String json) {
        List<String> names = new ArrayList<>();
        Matcher matcher = VARIABLE_REFERENCE.matcher(json);
        while (matcher.find()) {
            names.add(matcher.group(1));
        }
        return names;
    }
}
