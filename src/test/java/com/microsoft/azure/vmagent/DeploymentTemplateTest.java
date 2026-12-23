package com.microsoft.azure.vmagent;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.empty;
import static org.hamcrest.Matchers.is;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.RETURNS_DEEP_STUBS;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.azure.resourcemanager.AzureResourceManager;
import com.azure.resourcemanager.compute.models.GalleryImageVersion;
import com.azure.resourcemanager.compute.models.GalleryImageVersionStorageProfile;
import com.azure.resourcemanager.compute.models.DataDiskImage;
import com.azure.resourcemanager.compute.models.GalleryDataDiskImage;
import com.azure.resourcemanager.compute.models.ImageDataDisk;
import com.azure.resourcemanager.compute.models.PurchasePlan;
import com.azure.resourcemanager.compute.models.VirtualMachineCustomImage;
import com.azure.resourcemanager.compute.models.VirtualMachineImage;
import com.azure.resourcemanager.resources.fluentcore.arm.AvailabilityZoneId;
import com.azure.resourcemanager.resources.models.Deployment;
import com.azure.resourcemanager.storage.models.StorageAccount;
import com.azure.resourcemanager.storage.models.StorageAccountKey;
import com.cloudbees.jenkins.plugins.sshcredentials.impl.BasicSSHUserPrivateKey;
import com.cloudbees.plugins.credentials.CredentialsProvider;
import com.cloudbees.plugins.credentials.CredentialsScope;
import com.cloudbees.plugins.credentials.SystemCredentialsProvider;
import com.cloudbees.plugins.credentials.impl.UsernamePasswordCredentialsImpl;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.fasterxml.jackson.databind.node.TextNode;
import com.microsoft.azure.vmagent.availability.AvailabilitySet;
import com.microsoft.azure.vmagent.disktype.PerformanceDataDiskType;
import com.microsoft.azure.vmagent.disktype.PremiumSSDv2;
import com.microsoft.azure.vmagent.disktype.UltraDisk;
import com.microsoft.azure.vmagent.initscript.InlineInitScript;
import com.microsoft.azure.vmagent.initscript.UrlInitScript;
import com.microsoft.azure.vmagent.exceptions.AzureCloudException;
import com.microsoft.azure.vmagent.availability.AvailabilityZone;
import com.microsoft.azure.vmagent.availability.VirtualMachineScaleSet;
import com.microsoft.azure.vmagent.image.AzureImage;
import com.microsoft.azure.vmagent.image.BuiltInImage;
import com.microsoft.azure.vmagent.image.GalleryImage;
import com.microsoft.azure.vmagent.image.ManagedImage;
import com.microsoft.azure.vmagent.image.MarketplaceImage;
import com.microsoft.azure.vmagent.image.VhdImage;
import com.microsoft.azure.vmagent.launcher.AzureInboundLauncher;
import com.microsoft.azure.vmagent.os.DomainJoin;
import com.microsoft.azure.vmagent.os.LinuxOSConfiguration;
import com.microsoft.azure.vmagent.os.WindowsOSConfiguration;
import com.microsoft.azure.vmagent.osdisk.EphemeralOSDisk;
import com.microsoft.azure.vmagent.osdisk.ManagedOSDisk;
import com.microsoft.azure.vmagent.resources.ExistingStorageAccount;
import com.microsoft.azure.vmagent.resources.ExistingResourceGroup;
import com.microsoft.azure.vmagent.util.AzureUtil;
import com.microsoft.azure.vmagent.util.Constants;
import com.microsoft.jenkins.credentials.AzureResourceManagerCache;
import hudson.model.Descriptor;
import hudson.util.Secret;
import jenkins.slaves.JnlpAgentReceiver;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.apache.commons.lang3.reflect.FieldUtils;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.jvnet.hudson.test.JenkinsRule;
import org.jvnet.hudson.test.junit.jupiter.WithJenkins;
import org.mockito.ArgumentCaptor;
import org.mockito.MockedStatic;
import com.microsoft.azure.vmagent.security.ConfidentialVM;
import com.microsoft.azure.vmagent.security.TrustedLaunch;
import com.microsoft.azure.vmagent.identity.UserAssignedIdentity;

/**
 * Checks the ARM template and parameters that a deployment sends to Azure, for templates covering the images,
 * operating systems, launchers and options, against the expected JSON in {@code src/test/resources/.../deployment}.
 * Run with {@code -Ddeployment.update=true} to write the expected files from the current code.
 */
@WithJenkins
class DeploymentTemplateTest {

    private static final ObjectMapper MAPPER = new ObjectMapper()
            .enable(SerializationFeature.INDENT_OUTPUT)
            .enable(SerializationFeature.ORDER_MAP_ENTRIES_BY_KEYS);

    private static final Path EXPECTED = Paths.get(
            "src/test/resources/com/microsoft/azure/vmagent/deployment");


    private static JenkinsRule j;

    @BeforeAll
    static void setUp(JenkinsRule rule) throws Exception {
        j = rule;
        List<com.cloudbees.plugins.credentials.Credentials> credentials =
                SystemCredentialsProvider.getInstance().getCredentials();
        credentials.add(new UsernamePasswordCredentialsImpl(
                CredentialsScope.GLOBAL, "admin-password", null, "azureuser", "Adm1n-Passw0rd!"));
        credentials.add(new BasicSSHUserPrivateKey(CredentialsScope.GLOBAL, "admin-key", "azureuser",
                new BasicSSHUserPrivateKey.DirectEntryPrivateKeySource(
                        Files.readString(EXPECTED.resolve("admin-key.pem"), StandardCharsets.UTF_8)), null, null));
        credentials.add(new UsernamePasswordCredentialsImpl(
                CredentialsScope.GLOBAL, "domain-join", null, "joiner", "D0main-Passw0rd!"));
        credentials.add(new UsernamePasswordCredentialsImpl(
                CredentialsScope.GLOBAL, "agent-service", null, "svc-agent", "Serv1ce-Passw0rd!"));
        SystemCredentialsProvider.getInstance().save();
    }

    /**
     * A template to deploy and what Azure reports about its image.
     */
    record Case(String name, Consumer<AzureVMAgentTemplate> template, Consumer<AzureResourceManager> azure) {
        @Override
        public String toString() {
            return name;
        }
    }

    private static Case of(String name, Consumer<AzureVMAgentTemplate> template) {
        return new Case(name, template, azure -> { });
    }

    private static Case of(String name, Consumer<AzureVMAgentTemplate> template,
                           Consumer<AzureResourceManager> azure) {
        return new Case(name, template, azure);
    }

    private static Consumer<AzureVMAgentTemplate> image(AzureImage image) {
        return t -> t.setImage(image);
    }

    private static Consumer<AzureVMAgentTemplate> linux() {
        return t -> t.setOperatingSystem(new LinuxOSConfiguration());
    }

    private static Consumer<AzureVMAgentTemplate> windows(Consumer<WindowsOSConfiguration> configure) {
        return t -> {
            WindowsOSConfiguration windows = new WindowsOSConfiguration();
            configure.accept(windows);
            t.setOperatingSystem(windows);
        };
    }

    private static Consumer<AzureVMAgentTemplate> inbound() {
        return t -> t.setLauncher(new AzureInboundLauncher());
    }


    private static Consumer<AzureVMAgentTemplate> password() {
        // the credentials are only set by the constructor
        return t -> {
            try {
                FieldUtils.writeField(t, "credentialsId", "admin-password", true);
            } catch (IllegalAccessException e) {
                throw new AssertionError(e);
            }
        };
    }

    private static void size(AzureVMAgentTemplate template, String size) {
        // the size is only set by the constructor
        try {
            FieldUtils.writeField(template, "virtualMachineSize", size, true);
        } catch (IllegalAccessException e) {
            throw new AssertionError(e);
        }
    }

    @SafeVarargs
    private static Consumer<AzureVMAgentTemplate> all(Consumer<AzureVMAgentTemplate>... steps) {
        return t -> {
            for (Consumer<AzureVMAgentTemplate> step : steps) {
                step.accept(t);
            }
        };
    }

    private static MarketplaceImage ubuntu() {
        MarketplaceImage image = new MarketplaceImage("Canonical", "ubuntu-24_04-lts", "server");
        image.setVersion("latest");
        return image;
    }

    private static MarketplaceImage windowsServer() {
        MarketplaceImage image = new MarketplaceImage("MicrosoftWindowsServer", "WindowsServer",
                "2022-datacenter-azure-edition");
        image.setVersion("latest");
        return image;
    }

    private static MarketplaceImage ubuntuConfidential() {
        MarketplaceImage image = new MarketplaceImage("Canonical", "ubuntu-24_04-lts", "cvm");
        image.setVersion("latest");
        return image;
    }

    private static ConfidentialVM confidential(String securityEncryptionType) {
        ConfidentialVM confidential = new ConfidentialVM();
        confidential.setSecurityEncryptionType(securityEncryptionType);
        return confidential;
    }

    private static final String DISK_ENCRYPTION_SET_ID =
            "/subscriptions/sub/resourceGroups/keys-rg/providers/Microsoft.Compute/diskEncryptionSets/agents";

    private static final String MANAGED_IMAGE_ID =
            "/subscriptions/sub/resourceGroups/images/providers/Microsoft.Compute/images/agent";

    private static GalleryImage gallery(boolean specialized) {
        GalleryImage image = new GalleryImage("gallery-rg", "gallery", "agent");
        image.setVersion("1.0.0");
        image.setSubscriptionId("gallery-sub");
        image.setSpecialized(specialized);
        return image;
    }

    private static Consumer<AzureResourceManager> marketplaceDataDisk() {
        return azure -> {
            VirtualMachineImage image = mock(VirtualMachineImage.class);
            when(image.dataDiskImages()).thenReturn(Map.of(0, mock(DataDiskImage.class)));
            when(azure.virtualMachineImages().getImage(anyString(), anyString(), anyString(), anyString(),
                    anyString())).thenReturn(image);
        };
    }

    private static Consumer<AzureResourceManager> imagePlan() {
        return azure -> {
            VirtualMachineImage image = mock(VirtualMachineImage.class);
            PurchasePlan plan = new PurchasePlan().withName("plan").withPublisher("publisher").withProduct("product");
            when(image.plan()).thenReturn(plan);
            when(azure.virtualMachineImages().getImage(anyString(), anyString(), anyString(), anyString(),
                    anyString())).thenReturn(image);
        };
    }

    private static Consumer<AzureResourceManager> customImage() {
        return azure -> {
            VirtualMachineCustomImage image = mock(VirtualMachineCustomImage.class);
            when(image.dataDiskImages()).thenReturn(Map.of(0, new ImageDataDisk().withLun(0)));
            when(image.tags()).thenReturn(Map.of(
                    "PlanInfo", "plan", "PlanProduct", "product", "PlanPublisher", "publisher"));
            when(azure.virtualMachineCustomImages().getById(MANAGED_IMAGE_ID)).thenReturn(image);
        };
    }

    private static Consumer<AzureResourceManager> galleryVersion() {
        return azure -> {
            GalleryImageVersion version = mock(GalleryImageVersion.class);
            when(version.id()).thenReturn("/subscriptions/gallery-sub/resourceGroups/gallery-rg/providers/"
                    + "Microsoft.Compute/galleries/gallery/images/agent/versions/1.0.0");
            GalleryImageVersionStorageProfile storage = new GalleryImageVersionStorageProfile()
                    .withDataDiskImages(List.of(new GalleryDataDiskImage().withLun(1)));
            when(version.storageProfile()).thenReturn(storage);
            when(version.tags()).thenReturn(Map.of());
            when(azure.galleryImageVersions().getByGalleryImage("gallery-rg", "gallery", "agent", "1.0.0"))
                    .thenReturn(version);
        };
    }

    static Stream<Case> cases() {
        return Stream.of(
                // built-in images
                of("built-in-ubuntu", image(new BuiltInImage(Constants.UBUNTU_2404_LTS))),
                of("built-in-windows", all(image(new BuiltInImage(Constants.WINDOWS_SERVER_2022)), password())),
                // marketplace images, by operating system and launcher
                of("marketplace-linux-ssh", all(image(ubuntu()), linux()), imagePlan()),
                of("marketplace-linux-inbound", all(image(ubuntu()), linux(), inbound(),
                        t -> t.setInitScript(new InlineInitScript("echo hello")))),
                of("marketplace-windows-ssh", all(image(windowsServer()), windows(w -> { }), password())),
                of("marketplace-windows-inbound", all(image(windowsServer()), windows(w -> { }), password(),
                        inbound(), t -> t.setInitScript(new InlineInitScript("Write-Output hello")))),
                of("marketplace-windows-inbound-without-init-script", all(image(windowsServer()),
                        windows(w -> { }), password(), inbound())),
                // other images
                of("managed-image-linux", all(image(new ManagedImage(MANAGED_IMAGE_ID)), linux()), customImage()),
                of("managed-image-disk-encryption-set", all(image(new ManagedImage(MANAGED_IMAGE_ID)), linux(),
                        t -> t.setDiskEncryptionSetId("/subscriptions/sub/resourceGroups/keys-rg/providers/"
                                + "Microsoft.Compute/diskEncryptionSets/agents")), customImage()),
                of("gallery-linux", all(image(gallery(false)), linux()), galleryVersion()),
                of("gallery-specialized-linux", all(image(gallery(true)), linux()), galleryVersion()),
                of("vhd-linux", all(image(new VhdImage("https://store.blob.core.windows.net/vhds/agent.vhd")),
                        linux())),
                of("vhd-linux-inbound", all(image(new VhdImage("https://store.blob.core.windows.net/vhds/a.vhd")),
                        linux(), inbound())),
                of("vhd-disk-encryption-set", all(image(new VhdImage("https://store.blob.core.windows.net/vhds/a.vhd")),
                        linux(), t -> t.setDiskEncryptionSetId("/subscriptions/sub/resourceGroups/keys-rg/providers/"
                                + "Microsoft.Compute/diskEncryptionSets/agents"))),
                // virtual machine options
                of("linux-options", all(image(ubuntu()), linux(), t -> {
                    t.setSpotInstance(true);
                    t.setSecurityType(new TrustedLaunch());
                    t.setAcceleratedNetworking(true);
                    EphemeralOSDisk osDisk = new EphemeralOSDisk();
                    osDisk.setSize(64);
                    t.setOsDisk(osDisk);
                    t.setEncryptionAtHost(true);
                    t.setAvailabilityType(new AvailabilityZone("2"));
                    // a tag of the template's can't replace the VM a resource belongs to
                    t.setTags(List.of(new AzureTagPair("team", "ci"), new AzureTagPair("JenkinsVMName", "other")));
                    t.setDataDisks(List.of(new DataDisk(32, "ReadOnly", "Premium_LRS")));
                })),
                of("linux-managed-os-disk", all(image(ubuntu()), linux(), t -> {
                    ManagedOSDisk osDisk = new ManagedOSDisk();
                    osDisk.setStorageAccountType("Premium_LRS");
                    osDisk.setSize(64);
                    t.setOsDisk(osDisk);
                })),
                of("linux-boot-diagnostics", all(image(ubuntu()), linux(), t -> t.setBootDiagnostics(true))),
                of("linux-ephemeral-nvme", all(image(ubuntu()), linux(), t -> {
                    EphemeralOSDisk disk = new EphemeralOSDisk();
                    disk.setPlacement("NvmeDisk");
                    t.setOsDisk(disk);
                })),
                // confidential VMs, encrypting only the guest state by default
                of("linux-confidential", all(image(ubuntuConfidential()), linux(), t -> {
                    size(t, "Standard_DC2as_v5");
                    t.setSecurityType(new ConfidentialVM());
                    t.setEncryptionAtHost(true);
                    t.setDataDisks(List.of(new DataDisk(32, "ReadOnly", "Premium_LRS")));
                })),
                of("linux-confidential-ephemeral", all(image(ubuntuConfidential()), linux(), t -> {
                    size(t, "Standard_DC2ads_v5");
                    t.setSecurityType(confidential(ConfidentialVM.VM_GUEST_STATE_ONLY));
                    EphemeralOSDisk disk = new EphemeralOSDisk();
                    disk.setPlacement("ResourceDisk");
                    t.setOsDisk(disk);
                })),
                // the OS disk encrypted confidentially with a customer-managed key
                of("linux-confidential-disk-encryption-set", all(image(ubuntuConfidential()), linux(), t -> {
                    size(t, "Standard_DC2as_v5");
                    t.setSecurityType(confidential(ConfidentialVM.DISK_WITH_VM_GUEST_STATE));
                    t.setDiskEncryptionSetId(DISK_ENCRYPTION_SET_ID);
                })),
                of("linux-public-ip-prefix", all(image(ubuntu()), linux(), t -> t.setPublicIPPrefix(
                        "/subscriptions/sub/resourceGroups/network-rg/providers/Microsoft.Network/publicIPPrefixes/ci"))),
                of("linux-disk-performance", all(image(ubuntu()), linux(), t -> {
                    t.setAvailabilityType(new AvailabilityZone("2"));
                    t.setDataDisks(List.of(new DataDisk(32, "ReadOnly", "Premium_LRS"),
                            performanceDisk(64, new UltraDisk(), 5000, 200),
                            performanceDisk(128, new PremiumSSDv2(), 4000, null)));
                })),
                // a pre-filled cache disk from a snapshot, keeping its size, and a larger Premium SSD v2 copy of a
                // disk with its own performance, both encrypted with the template's set
                of("linux-disk-from-snapshot", all(image(ubuntu()), linux(), t -> {
                    t.setAvailabilityType(new AvailabilityZone("3"));
                    t.setDiskEncryptionSetId("/subscriptions/sub/resourceGroups/keys-rg/providers/"
                            + "Microsoft.Compute/diskEncryptionSets/agents");
                    DataDisk cache = new DataDisk(0, "ReadOnly", "Premium_LRS");
                    cache.setSourceResourceId(
                            "/subscriptions/sub/resourceGroups/images-rg/providers/Microsoft.Compute/snapshots/cache");
                    DataDisk tools = performanceDisk(256, new PremiumSSDv2(), 6000, 250);
                    tools.setSourceResourceId(
                            "/subscriptions/sub/resourceGroups/images-rg/providers/Microsoft.Compute/disks/tools");
                    t.setDataDisks(List.of(new DataDisk(32, null, "Standard_LRS"), cache, tools));
                })),
                of("linux-ultra-disk", all(image(ubuntu()), linux(), t -> {
                    t.setAvailabilityType(new AvailabilityZone("1"));
                    t.setDataDisks(List.of(new DataDisk(64, "ReadOnly", "UltraSSD_LRS")));
                })),
                of("linux-disk-encryption-set", all(image(ubuntu()), linux(), t -> {
                    t.setDiskEncryptionSetId("/subscriptions/sub/resourceGroups/keys-rg/providers/"
                            + "Microsoft.Compute/diskEncryptionSets/agents");
                    t.setAvailabilityType(new AvailabilityZone("1"));
                    t.setDataDisks(List.of(new DataDisk(32, "ReadOnly", "Premium_LRS"),
                            performanceDisk(64, new UltraDisk(), 5000, null)));
                })),
                // without encryption at host, an ephemeral OS disk isn't encrypted with the set, only the data disks are
                of("linux-ephemeral-disk-encryption-set", all(image(ubuntu()), linux(), t -> {
                    t.setOsDisk(new EphemeralOSDisk());
                    t.setDiskEncryptionSetId("/subscriptions/sub/resourceGroups/keys-rg/providers/"
                            + "Microsoft.Compute/diskEncryptionSets/agents");
                    t.setDataDisks(List.of(new DataDisk(32, "ReadOnly", "Premium_LRS")));
                })),
                // with encryption at host, the ephemeral OS disk is encrypted with the set too
                of("linux-ephemeral-encryption-at-host-disk-encryption-set", all(image(ubuntu()), linux(), t -> {
                    t.setOsDisk(new EphemeralOSDisk());
                    t.setEncryptionAtHost(true);
                    t.setDiskEncryptionSetId("/subscriptions/sub/resourceGroups/keys-rg/providers/"
                            + "Microsoft.Compute/diskEncryptionSets/agents");
                })),
                // a marketplace image's own data disks get the set too, and the template's skip their LUNs
                of("marketplace-disk-encryption-set", all(image(ubuntu()), linux(), t -> {
                    t.setDiskEncryptionSetId("/subscriptions/sub/resourceGroups/keys-rg/providers/"
                            + "Microsoft.Compute/diskEncryptionSets/agents");
                    t.setDataDisks(List.of(new DataDisk(32, "ReadOnly", "Premium_LRS")));
                }), marketplaceDataDisk()),
                of("linux-network", all(image(ubuntu()), linux(), t -> {
                    t.setVirtualNetworkName("vnet");
                    t.setVirtualNetworkResourceGroupName("network-rg");
                    t.setSubnetName("agents");
                    t.setUsePrivateIP(true);
                    t.setNsgName("agents-nsg");
                })),
                of("linux-existing-vnet-same-group", all(image(ubuntu()), linux(), t -> {
                    t.setVirtualNetworkName("vnet");
                    t.setSubnetName("agents");
                })),
                of("linux-managed-identities", all(image(ubuntu()), linux(), t -> {
                    t.setEnableMSI(true);
                    t.setUserAssignedIdentity(new UserAssignedIdentity("/subscriptions/sub/resourceGroups/ids/providers/"
                            + "Microsoft.ManagedIdentity/userAssignedIdentities/agent"));
                })),
                of("linux-system-identity", all(image(ubuntu()), linux(), t -> t.setEnableMSI(true))),
                of("linux-availability-set", all(image(ubuntu()), linux(),
                        t -> t.setAvailabilityType(new AvailabilitySet("agents-set")))),
                of("linux-any-zone", all(image(ubuntu()), linux(),
                        t -> t.setAvailabilityType(new AvailabilityZone(AvailabilityZone.AZURE_SELECTED)))),
                of("linux-scale-set", all(image(ubuntu()), linux(),
                        t -> t.setAvailabilityType(new VirtualMachineScaleSet("agents-vmss"))),
                        azure -> when(azure.virtualMachineScaleSets().getByResourceGroup(anyString(), anyString())
                                .availabilityZones()).thenReturn(java.util.Set.of(AvailabilityZoneId.ZONE_1))),
                of("linux-license", all(image(ubuntu()), t -> {
                    LinuxOSConfiguration linux = new LinuxOSConfiguration();
                    linux.setLicenseType("RHEL_BYOS");
                    t.setOperatingSystem(linux);
                })),
                of("linux-inbound-entra-id-storage", all(image(ubuntu()), linux(), inbound(), t -> {
                    ExistingStorageAccount storage = new ExistingStorageAccount("agentstore");
                    storage.setUseEntraId(true);
                    t.setStorageAccount(storage);
                    t.setUserAssignedIdentity(new UserAssignedIdentity("/subscriptions/sub/resourceGroups/ids/providers/"
                            + "Microsoft.ManagedIdentity/userAssignedIdentities/agent"));
                }), azure -> when(azure.identities().getById(anyString()).clientId()).thenReturn("uami-client")),
                of("windows-options", all(image(windowsServer()), password(), inbound(),
                        t -> t.setInitScript(new InlineInitScript("Write-Output hello")), windows(w -> {
                            w.setDisableWindowsUpdates(true);
                            AutoLogon autoLogon = new AutoLogon();
                            autoLogon.setScript("Write-Output logged-on");
                            w.setAutoLogon(autoLogon);
                            DomainJoin domainJoin = new DomainJoin("example.com", "domain-join");
                            domainJoin.setOuPath("OU=Agents,DC=example,DC=com");
                            w.setDomainJoin(domainJoin);
                            w.setAgentServiceCredentialsId("agent-service");
                            w.setLicenseType(Constants.LICENSE_TYPE_WINDOWS_SERVER);
                        })))
        );
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("cases")
    void deploymentTemplate(Case testCase) throws Exception {
        AzureResourceManager azure = mock(AzureResourceManager.class, RETURNS_DEEP_STUBS);
        StorageAccount storageAccount = mock(StorageAccount.class, RETURNS_DEEP_STUBS);
        when(storageAccount.endPoints().primary().blob()).thenReturn("https://agentstore.blob.core.windows.net/");
        StorageAccountKey key = mock(StorageAccountKey.class);
        when(key.value()).thenReturn("storage-key");
        when(storageAccount.getKeys()).thenReturn(List.of(key));
        when(azure.storageAccounts().getByResourceGroup(anyString(), anyString())).thenReturn(storageAccount);
        when(azure.virtualMachineImages().getImage(anyString(), anyString(), anyString(), anyString(), anyString()))
                .thenReturn(null);
        testCase.azure().accept(azure);

        AzureVMCloud cloud = new AzureVMCloud("azure", "azure-cred", new ExistingResourceGroup("agents-rg"));
        cloud.setCloudTags(List.of(new AzureTagPair("owner", "platform")));
        AzureVMAgentTemplate template = new AzureVMAgentTemplate(
                "agent", "UK South", "Standard_D2s_v5", "admin-key", null);
        template.setStorageAccount(new ExistingStorageAccount("agentstore"));
        testCase.template().accept(template);
        cloud.setVmTemplates(List.of(template));

        AzureVMManagementServiceDelegate delegate = spy(AzureVMManagementServiceDelegate.getInstance(
                azure, "azure-cred"));
        doReturn("https://agentstore.blob.core.windows.net/jenkinsarm/init-script")
                .when(delegate).uploadCustomScript(any(), anyString(), any());
        AzureVMAgentCleanUpTask.DeploymentRegistrar registrar = mock(AzureVMAgentCleanUpTask.DeploymentRegistrar.class);
        when(registrar.getDeploymentTag()).thenReturn(new AzureUtil.DeploymentTag("jenkins/1"));

        Deployment.DefinitionStages.WithTemplate withTemplate =
                mock(Deployment.DefinitionStages.WithTemplate.class, RETURNS_DEEP_STUBS);
        when(azure.deployments().define(anyString()).withExistingResourceGroup(anyString()))
                .thenReturn(withTemplate);

        AzureVMDeploymentInfo info;
        try (MockedStatic<AzureResourceManagerCache> cache = mockStatic(AzureResourceManagerCache.class)) {
            cache.when(() -> AzureResourceManagerCache.get(anyString(), anyString())).thenReturn(azure);
            info = delegate.createDeployment(template, 2, registrar);
        }

        ArgumentCaptor<String> templateJson = ArgumentCaptor.forClass(String.class);
        verify(withTemplate).withTemplate(templateJson.capture());
        ArgumentCaptor<String> parametersJson = ArgumentCaptor.forClass(String.class);
        verify(withTemplate.withTemplate(anyString())).withParameters(parametersJson.capture());

        ObjectNode actual = MAPPER.createObjectNode();
        actual.set("template", MAPPER.readTree(templateJson.getValue()));
        actual.set("parameters", MAPPER.readTree(parametersJson.getValue()));
        assertReferencesAreDefined(actual);
        assertNoSecretsInTemplate(templateJson.getValue(), info);
        String normalized = normalize(actual, info);

        Path file = EXPECTED.resolve(testCase.name() + ".json");
        if (Boolean.getBoolean("deployment.update")) {
            Files.createDirectories(EXPECTED);
            Files.writeString(file, normalized, StandardCharsets.UTF_8);
        }
        assertEquals(Files.readString(file, StandardCharsets.UTF_8), normalized,
                "the deployment of " + testCase.name() + " changed, see " + file);
    }

    @Test
    void windowsInboundAgentsRunAScriptFetchedFromAUrl() {
        AzureVMCloud cloud = new AzureVMCloud("azure", "azure-cred", new ExistingResourceGroup("agents-rg"));
        AzureVMAgentTemplate template = new AzureVMAgentTemplate(
                "agent", "UK South", "Standard_D2s_v5", "admin-key", null);
        all(image(windowsServer()), windows(w -> { }), password(), inbound()).accept(template);
        cloud.setVmTemplates(List.of(template));
        assertEquals(false, DeploymentTemplate.usesCustomScriptExtension(template));

        // without an inline script, the one fetched from the URL still needs the custom script extension to run
        template.setInitScript(new UrlInitScript("https://example.com/init.ps1"));
        assertEquals(true, DeploymentTemplate.usesCustomScriptExtension(template));
    }

    @Test
    void rejectsCredentialsThatAreNeitherAPasswordNorAKey() {
        AzureVMCloud cloud = new AzureVMCloud("azure", "azure-cred", new ExistingResourceGroup("agents-rg"));
        AzureVMAgentTemplate template = new AzureVMAgentTemplate(
                "agent", "UK South", "Standard_D2s_v5", "admin-key", null);
        template.setStorageAccount(new ExistingStorageAccount("agentstore"));
        cloud.setVmTemplates(List.of(template));
        DeploymentTemplate.Inputs inputs = new DeploymentTemplate.Inputs();
        inputs.vmBaseName = "agent";
        inputs.count = 1;
        inputs.location = "uksouth";
        inputs.adminUsername = "azureuser";

        AzureCloudException e = assertThrows(AzureCloudException.class,
                () -> DeploymentTemplate.build(template, inputs));
        assertThat(e.getMessage(), containsString("username with a password or an SSH key"));
    }

    @Test
    void rejectsAUserAssignedIdentityWithoutAnId() {
        AzureVMCloud cloud = new AzureVMCloud("azure", "azure-cred", new ExistingResourceGroup("agents-rg"));
        AzureVMAgentTemplate template = new AzureVMAgentTemplate(
                "agent", "UK South", "Standard_D2s_v5", "admin-key", null);
        template.setStorageAccount(new ExistingStorageAccount("agentstore"));
        template.setUserAssignedIdentity(new UserAssignedIdentity(" "));
        cloud.setVmTemplates(List.of(template));
        DeploymentTemplate.Inputs inputs = new DeploymentTemplate.Inputs();
        inputs.vmBaseName = "agent";
        inputs.count = 1;
        inputs.location = "uksouth";
        inputs.adminUsername = "azureuser";
        inputs.adminPassword = "not-used";

        AzureCloudException e = assertThrows(AzureCloudException.class,
                () -> DeploymentTemplate.build(template, inputs));
        assertThat(e.getMessage(), containsString("no resource ID"));
        // checked before the init script is uploaded and the identity is looked up for the storage account
        e = assertThrows(AzureCloudException.class, () -> DeploymentTemplate.verifyIdentity(template));
        assertThat(e.getMessage(), containsString("no resource ID"));
    }

    @Test
    void rejectsDisksThatSetTheirPerformanceInAZoneChosenByAzure() {
        AzureVMCloud cloud = new AzureVMCloud("azure", "azure-cred", new ExistingResourceGroup("agents-rg"));
        AzureVMAgentTemplate template = new AzureVMAgentTemplate(
                "agent", "UK South", "Standard_D2s_v5", "admin-key", null);
        template.setStorageAccount(new ExistingStorageAccount("agentstore"));
        template.setAvailabilityType(new AvailabilityZone(AvailabilityZone.AZURE_SELECTED));
        template.setDataDisks(List.of(performanceDisk(64, new UltraDisk(), 5000, null)));
        cloud.setVmTemplates(List.of(template));
        DeploymentTemplate.Inputs inputs = new DeploymentTemplate.Inputs();
        inputs.vmBaseName = "agent";
        inputs.count = 1;
        inputs.location = "uksouth";
        inputs.adminUsername = "azureuser";

        AzureCloudException e = assertThrows(AzureCloudException.class,
                () -> DeploymentTemplate.build(template, inputs));
        assertThat(e.getMessage(), containsString("specific availability zone"));
        // and before anything is uploaded for the deployment
        e = assertThrows(AzureCloudException.class, () -> DeploymentTemplate.verifyDataDisks(template));
        assertThat(e.getMessage(), containsString("specific availability zone"));
    }

    private static AzureVMAgentTemplate confidentialTemplate(Consumer<AzureVMAgentTemplate> configure) {
        AzureVMCloud cloud = new AzureVMCloud("azure", "azure-cred", new ExistingResourceGroup("agents-rg"));
        AzureVMAgentTemplate template = new AzureVMAgentTemplate(
                "agent", "UK South", "Standard_DC2as_v5", "admin-key", null);
        template.setStorageAccount(new ExistingStorageAccount("agentstore"));
        all(image(ubuntuConfidential()), linux()).accept(template);
        configure.accept(template);
        cloud.setVmTemplates(List.of(template));
        return template;
    }

    private static DeploymentTemplate.Inputs inputs() {
        DeploymentTemplate.Inputs inputs = new DeploymentTemplate.Inputs();
        inputs.vmBaseName = "agent";
        inputs.count = 1;
        inputs.location = "uksouth";
        inputs.adminUsername = "azureuser";
        inputs.adminPublicKey = "ssh-rsa AAAA";
        return inputs;
    }

    private static String refusal(AzureVMAgentTemplate template, DeploymentTemplate.Inputs inputs) {
        return assertThrows(AzureCloudException.class, () -> DeploymentTemplate.build(template, inputs))
                .getMessage();
    }

    @Test
    void aConfidentialVMHasItsOwnSecurityType() throws Exception {
        AzureVMAgentTemplate template = confidentialTemplate(t -> t.setSecurityType(new ConfidentialVM()));
        JsonNode vm = null;
        for (JsonNode resource : DeploymentTemplate.build(template, inputs()).template().get("resources")) {
            if ("Microsoft.Compute/virtualMachines".equals(resource.get("type").asText())) {
                vm = resource;
            }
        }
        assertThat(vm.at("/properties/securityProfile/securityType").asText(), is("ConfidentialVM"));
        assertThat(vm.at("/properties/storageProfile/osDisk/managedDisk/securityProfile/securityEncryptionType")
                .asText(), is(ConfidentialVM.VM_GUEST_STATE_ONLY));
    }

    @Test
    void refusesConfidentialVMsWithAcceleratedNetworking() {
        AzureVMAgentTemplate template = confidentialTemplate(t -> {
            t.setSecurityType(new ConfidentialVM());
            t.setAcceleratedNetworking(true);
        });
        assertThat(refusal(template, inputs()), containsString("accelerated networking"));
    }

    @Test
    void refusesAnEphemeralOSDiskEncryptedConfidentially() {
        AzureVMAgentTemplate template = confidentialTemplate(t -> {
            t.setSecurityType(confidential(ConfidentialVM.DISK_WITH_VM_GUEST_STATE));
            t.setOsDisk(new EphemeralOSDisk());
        });
        assertThat(refusal(template, inputs()), containsString("ephemeral OS disk"));
    }

    @Test
    void refusesADiskEncryptionSetWhenOnlyTheGuestStateIsEncrypted() {
        AzureVMAgentTemplate template = confidentialTemplate(t -> {
            t.setSecurityType(confidential(ConfidentialVM.VM_GUEST_STATE_ONLY));
            t.setDiskEncryptionSetId(DISK_ENCRYPTION_SET_ID);
        });
        assertThat(refusal(template, inputs()), containsString("DiskWithVMGuestState"));
    }

    @Test
    void refusesOtherDisksForTheConfidentialDiskEncryptionSet() {
        Consumer<AzureVMAgentTemplate> withSet = t -> {
            t.setSecurityType(confidential(ConfidentialVM.DISK_WITH_VM_GUEST_STATE));
            t.setDiskEncryptionSetId(DISK_ENCRYPTION_SET_ID);
        };
        AzureVMAgentTemplate dataDisks = confidentialTemplate(all(withSet,
                t -> t.setDataDisks(List.of(new DataDisk(32, "ReadOnly", "Premium_LRS")))));
        assertThat(refusal(dataDisks, inputs()), containsString("ConfidentialVmEncryptedWithCustomerKey"));

        DeploymentTemplate.Inputs imageDataDisks = inputs();
        imageDataDisks.imageDataDiskLuns = List.of(0);
        assertThat(refusal(confidentialTemplate(withSet), imageDataDisks),
                containsString("ConfidentialVmEncryptedWithCustomerKey"));

        AzureVMAgentTemplate vhd = confidentialTemplate(all(withSet,
                image(new VhdImage("https://store.blob.core.windows.net/vhds/a.vhd"))));
        assertThat(refusal(vhd, inputs()), containsString("ConfidentialVmEncryptedWithCustomerKey"));
    }

    @Test
    void refusesAnUnknownConfidentialEncryptionType() {
        AzureVMAgentTemplate template = confidentialTemplate(
                t -> t.setSecurityType(confidential("NonPersistedTPM")));
        assertThat(refusal(template, inputs()), containsString("NonPersistedTPM"));
    }

    @Test
    void agentServiceCredentialsNeedAScriptToSetTheServiceUpWith() throws Exception {
        AzureVMAgentTemplate template = new AzureVMAgentTemplate(
                "agent", "UK South", "Standard_D2s_v5", "admin-key", null);
        all(image(windowsServer()), password(), inbound(), t -> t.setInitScript(new UrlInitScript(
                "https://example.com/init.ps1")), windows(w -> w.setAgentServiceCredentialsId("agent-service")))
                .accept(template);

        // a URL that returns an empty script
        assertThrows(AzureCloudException.class,
                () -> AzureVMManagementServiceDelegate.verifyFetchedScript(template, " "));
        AzureVMManagementServiceDelegate.verifyFetchedScript(template, "Write-Output hello");
        AzureVMAgentTemplate.verifyAgentService(template);

        // saved, when it's created as when it's edited, without a script
        template.setInitScript(new InlineInitScript(""));
        assertThrows(Descriptor.FormException.class, () -> AzureVMAgentTemplate.verifyAgentService(template));
    }

    @Test
    void theTemplatesDataDisksGoAfterTheImagesOrTakeTheLunsTheyLeaveFree() throws Exception {
        AzureVMCloud cloud = new AzureVMCloud("azure", "azure-cred", new ExistingResourceGroup("agents-rg"));
        AzureVMAgentTemplate template = new AzureVMAgentTemplate(
                "agent", "UK South", "Standard_D2s_v5", "admin-key", null);
        template.setStorageAccount(new ExistingStorageAccount("agentstore"));
        template.setDataDisks(List.of(new DataDisk(32, "ReadOnly", "Premium_LRS"),
                new DataDisk(32, "ReadOnly", "Premium_LRS")));
        cloud.setVmTemplates(List.of(template));
        DeploymentTemplate.Inputs inputs = new DeploymentTemplate.Inputs();
        inputs.vmBaseName = "agent";
        inputs.count = 1;
        inputs.location = "uksouth";
        inputs.adminUsername = "azureuser";
        inputs.adminPublicKey = "ssh-rsa AAAA";
        // Azure refuses a LUN past the size's disk limit, so the template's disks can't go after LUN 63
        inputs.imageDataDiskLuns.addAll(List.of(1, 63));

        JsonNode vm = null;
        for (JsonNode resource : DeploymentTemplate.build(template, inputs).template().get("resources")) {
            if ("Microsoft.Compute/virtualMachines".equals(resource.get("type").asText())) {
                vm = resource;
            }
        }
        List<Integer> luns = new ArrayList<>();
        vm.path("properties").path("storageProfile").path("dataDisks").forEach(d -> luns.add(d.get("lun").asInt()));
        assertThat(luns, is(List.of(1, 63, 0, 2)));

        // otherwise after the image's, as they always were, for scripts that mount them by LUN
        inputs.imageDataDiskLuns.clear();
        inputs.imageDataDiskLuns.add(1);
        luns.clear();
        for (JsonNode resource : DeploymentTemplate.build(template, inputs).template().get("resources")) {
            if ("Microsoft.Compute/virtualMachines".equals(resource.get("type").asText())) {
                resource.path("properties").path("storageProfile").path("dataDisks")
                        .forEach(d -> luns.add(d.get("lun").asInt()));
            }
        }
        assertThat(luns, is(List.of(1, 2, 3)));

        // a marketplace image's, which weren't listed before, are skipped by the template's, which start at 0
        inputs.dataDisksAfterImages = false;
        luns.clear();
        for (JsonNode resource : DeploymentTemplate.build(template, inputs).template().get("resources")) {
            if ("Microsoft.Compute/virtualMachines".equals(resource.get("type").asText())) {
                resource.path("properties").path("storageProfile").path("dataDisks")
                        .forEach(d -> luns.add(d.get("lun").asInt()));
            }
        }
        assertThat(luns, is(List.of(1, 0, 2)));
    }

    @Test
    void theSettingsAConfidentialVMCantHaveAreFoundWhenTheTemplateIsVerified() {
        AzureVMAgentTemplate template = confidentialTemplate(t -> {
            t.setSecurityType(confidential(ConfidentialVM.DISK_WITH_VM_GUEST_STATE));
            t.setOsDisk(new EphemeralOSDisk());
            t.setDiskEncryptionSetId(DISK_ENCRYPTION_SET_ID);
            image(new VhdImage("https://store.blob.core.windows.net/vhds/a.vhd")).accept(t);
        });

        List<String> problems = DeploymentTemplate.confidentialVMProblems(template);

        assertThat(problems.size(), is(2));
        assertThat(problems.get(0), containsString("ephemeral OS disk"));
        assertThat(problems.get(1), containsString("ConfidentialVmEncryptedWithCustomerKey"));
        assertThat(DeploymentTemplate.confidentialVMProblems(confidentialTemplate(
                t -> t.setSecurityType(confidential(ConfidentialVM.VM_GUEST_STATE_ONLY)))), is(empty()));
    }

    @Test
    void rejectsDisksThatCopyASnapshotInAZoneChosenByAzure() {
        DataDisk cache = new DataDisk(0, null, "Premium_LRS");
        cache.setSourceResourceId("/subscriptions/sub/resourceGroups/rg/providers/Microsoft.Compute/snapshots/cache");
        AzureCloudException e = assertThrows(AzureCloudException.class, () -> DeploymentTemplate.build(
                templateWithDisk(cache, new AvailabilityZone(AvailabilityZone.AZURE_SELECTED)), diskInputs()));
        assertThat(e.getMessage(), containsString("specific availability zone"));
    }

    @Test
    void aZoneRedundantCopyOfASnapshotIsRegional() throws Exception {
        DataDisk cache = new DataDisk(0, null, "Premium_ZRS");
        cache.setSourceResourceId("/subscriptions/sub/resourceGroups/rg/providers/Microsoft.Compute/snapshots/cache");

        ObjectNode disk = diskResource(DeploymentTemplate.build(
                templateWithDisk(cache, new AvailabilityZone("1")), inputs()));
        assertThat(disk.path("sku").path("name").asText(), is("Premium_ZRS"));
        // Azure refuses zones for a zone-redundant disk, which attaches to a VM in any zone
        assertThat(disk.has("zones"), is(false));
        assertDoesNotThrow(() -> DeploymentTemplate.verifyDataDisks(
                templateWithDisk(cache, new AvailabilityZone(AvailabilityZone.AZURE_SELECTED))));
    }

    private static ObjectNode diskResource(DeploymentTemplate.Deployment deployment) {
        for (JsonNode resource : deployment.template().path("resources")) {
            if ("Microsoft.Compute/disks".equals(resource.path("type").asText())) {
                return (ObjectNode) resource;
            }
        }
        throw new AssertionError("no disk resource");
    }

    @Test
    void rejectsPremiumV2DisksThatCopyASnapshotOutsideAZone() {
        DataDisk cache = new DataDisk(0, null, "PremiumV2_LRS");
        cache.setSourceResourceId("/subscriptions/sub/resourceGroups/rg/providers/Microsoft.Compute/snapshots/cache");
        // before anything is uploaded for the deployment
        AzureCloudException e = assertThrows(AzureCloudException.class,
                () -> DeploymentTemplate.verifyDataDisks(templateWithDisk(cache, null)));
        assertThat(e.getMessage(), containsString("specific availability zone"));
    }

    @Test
    void rejectsADiskSourceThatIsNotTheIdOfASnapshotOrDiskBeforeDeploying() {
        DataDisk cache = new DataDisk(0, null, "Premium_LRS");
        cache.setSourceResourceId("[concat('/subscriptions/', parameters('x'))]");
        AzureCloudException e = assertThrows(AzureCloudException.class,
                () -> DeploymentTemplate.verifyDataDisks(templateWithDisk(cache, new AvailabilityZone("1"))));
        assertThat(e.getMessage(), containsString("not the resource ID"));
    }

    @Test
    void rejectsADiskSizeThatIsNotPositiveUnlessACopyKeepsItsSourceSize() {
        String snapshot = "/subscriptions/sub/resourceGroups/rg/providers/Microsoft.Compute/snapshots/cache";
        DataDisk copy = new DataDisk(-1, null, "Premium_LRS");
        copy.setSourceResourceId(snapshot);
        AzureCloudException e = assertThrows(AzureCloudException.class,
                () -> DeploymentTemplate.verifyDataDisks(templateWithDisk(copy, new AvailabilityZone("1"))));
        assertThat(e.getMessage(), containsString("not -1"));
        assertThrows(AzureCloudException.class, () -> DeploymentTemplate.verifyDataDisks(
                templateWithDisk(new DataDisk(0, null, "Premium_LRS"), null)));

        DataDisk keepsItsSize = new DataDisk(0, null, "Premium_LRS");
        keepsItsSize.setSourceResourceId(snapshot);
        assertDoesNotThrow(() -> DeploymentTemplate.verifyDataDisks(
                templateWithDisk(keepsItsSize, new AvailabilityZone("1"))));
    }

    @Test
    void rejectsASourceThatIsNotASnapshotOrDisk() {
        DataDisk cache = new DataDisk(0, null, "Premium_LRS");
        cache.setSourceResourceId("[concat('/subscriptions/', subscription().subscriptionId)]");
        AzureCloudException e = assertThrows(AzureCloudException.class,
                () -> DeploymentTemplate.build(templateWithDisk(cache, null), diskInputs()));
        assertThat(e.getMessage(), containsString("not the resource ID of a snapshot or managed disk"));
    }

    private static AzureVMAgentTemplate templateWithDisk(DataDisk disk, AvailabilityZone zone) {
        AzureVMCloud cloud = new AzureVMCloud("azure", "azure-cred", new ExistingResourceGroup("agents-rg"));
        AzureVMAgentTemplate template = new AzureVMAgentTemplate(
                "agent", "UK South", "Standard_D2s_v5", "admin-key", null);
        template.setStorageAccount(new ExistingStorageAccount("agentstore"));
        if (zone != null) {
            template.setAvailabilityType(zone);
        }
        template.setDataDisks(List.of(disk));
        cloud.setVmTemplates(List.of(template));
        return template;
    }

    private static DeploymentTemplate.Inputs diskInputs() {
        DeploymentTemplate.Inputs inputs = new DeploymentTemplate.Inputs();
        inputs.vmBaseName = "agent";
        inputs.count = 1;
        inputs.location = "uksouth";
        inputs.adminUsername = "azureuser";
        return inputs;
    }

    @Test
    void onlyTheDataDisksOfTheVirtualMachineAreItsOwn() {
        assertThat(AzureVMCloud.isDataDiskOf("agent1", "Microsoft.Compute/disks", "agent1_DataDisk2"), is(true));
        assertThat(AzureVMCloud.isDataDiskOf("agent1", "Microsoft.Compute/disks", "agent10_DataDisk2"), is(false));
        assertThat(AzureVMCloud.isDataDiskOf("agent1", "Microsoft.Compute/virtualMachines", "agent1_DataDisk2"),
                is(false));
    }

    /**
     * Checks that every variable and parameter the template refers to is defined, and every parameter but the
     * count has a value.
     */
    private static void assertReferencesAreDefined(ObjectNode deployment) {
        JsonNode template = deployment.get("template");
        JsonNode values = deployment.get("parameters");
        String json = template.toString();
        Matcher variables = Pattern.compile("variables\\('([^']+)'\\)").matcher(json);
        while (variables.find()) {
            assertTrue(template.get("variables").has(variables.group(1)),
                    "variable " + variables.group(1) + " is not defined");
        }
        Matcher parameters = Pattern.compile("parameters\\('([^']+)'\\)").matcher(json);
        while (parameters.find()) {
            String name = parameters.group(1);
            assertTrue(template.get("parameters").has(name), "parameter " + name + " is not defined");
            assertTrue(name.equals("count") || values.has(name), "parameter " + name + " has no value");
        }
        template.get("parameters").fieldNames().forEachRemaining(name -> assertTrue(
                json.contains("parameters('" + name + "')"), "parameter " + name + " is not used"));
    }

    /**
     * Checks that passwords, keys and agent secrets are only passed as parameters, which Azure doesn't keep in the
     * deployment history, and not written into the template.
     */
    private static void assertNoSecretsInTemplate(String template, AzureVMDeploymentInfo info) {
        List<String> secrets = new ArrayList<>(List.of("Adm1n-Passw0rd!", "D0main-Passw0rd!", "Serv1ce-Passw0rd!",
                "storage-key"));
        for (int i = 0; i < info.getVmCount(); i++) {
            secrets.add(JnlpAgentReceiver.SLAVE_SECRET.mac(info.getVmBaseName() + i));
        }
        Base64.Encoder base64 = Base64.getEncoder();
        // auto-logon passes the admin password like this
        secrets.add(base64.encodeToString("Adm1n-Passw0rd!Password".getBytes(StandardCharsets.UTF_16LE)));
        // and the agent service account its password like this
        secrets.add(base64.encodeToString("Serv1ce-Passw0rd!".getBytes(StandardCharsets.UTF_8)));
        for (String secret : secrets) {
            assertFalse(template.contains(secret), "the template contains a secret");
        }
    }

    /**
     * Replaces the agent secrets, which depend on the Jenkins instance.
     */
    private static void maskSecrets(JsonNode node) {
        Iterator<Map.Entry<String, JsonNode>> fields = node.fields();
        while (fields.hasNext()) {
            Map.Entry<String, JsonNode> field = fields.next();
            if (field.getValue() instanceof ArrayNode secrets && field.getKey().toLowerCase().endsWith("secrets")) {
                for (int i = 0; i < secrets.size(); i++) {
                    secrets.set(i, TextNode.valueOf("<secret " + i + ">"));
                }
            } else {
                maskSecrets(field.getValue());
            }
        }
        if (node instanceof ArrayNode array) {
            array.forEach(DeploymentTemplateTest::maskSecrets);
        }
    }

    /**
     * Replaces the values that change with each deployment, and sorts the keys.
     */
    private static String normalize(ObjectNode deployment, AzureVMDeploymentInfo info) throws IOException {
        ObjectNode variables = (ObjectNode) deployment.get("template").get("variables");
        variables.put("resourceTag", "<deployment tag>");
        maskSecrets(deployment);
        String json = MAPPER.writeValueAsString(MAPPER.treeToValue(deployment, Object.class));
        return json.replace(info.getDeploymentName(), "<deployment>")
                .replace(jenkins.model.Jenkins.get().getRootUrl(), "<jenkins url>/")
                .replace(info.getVmBaseName(), "<vm>") + "\n";
    }

    private static DataDisk performanceDisk(int size, PerformanceDataDiskType type, Integer iops,
                                            Integer throughputMBps) {
        type.setIops(iops);
        type.setThroughputMBps(throughputMBps);
        DataDisk disk = new DataDisk(size);
        disk.setDiskType(type);
        return disk;
    }
}
