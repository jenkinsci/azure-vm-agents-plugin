# Agent template redesign: upgrade notes

The agent template page has been reorganised so it is easier to follow, and settings that only apply to one
operating system are now only shown for that operating system.

## Release notes

### What changed on the agent template page

* The page is split into sections, each linked from the side panel: General, Image, Operating system,
  Virtual machine, Storage, Networking, Managed identity, Agent connection, Startup and shutdown, and Retention.
* A new **Operating system** section, Linux or Windows, holds every operating system specific setting:
  * Linux: run the initialization script as root, and the RHEL / SLES license type.
  * Windows: install OpenSSH on first boot, disable Windows updates, the Windows license type,
    run the inbound agent service as another account, auto-logon, and Active Directory domain join, whose
    settings are only shown once "Join an Active Directory domain" is ticked.
* For a built-in image the operating system is selected from the image and cannot be changed.
* The image choice is now "Built-in image" or "Custom image", and the custom image sources are named after what
  Azure calls them: marketplace image, gallery image, managed image and VHD URI.
* Settings that were hidden under the custom image's "Advanced" button moved to the section they belong to:
  number of executors is under General, Java path, JVM options and remoting options are under Agent connection.
* "Disable template" is now an Enabled / Disabled toggle at the top of the page, like the one on job configuration
  pages. It is saved with the rest of the form.
* "Pre-install SSH in Windows agent" moved from the SSH launch method to the Windows settings, as
  "Install OpenSSH on first boot". Built-in images always install it, so it is hidden for them.
* The template status is no longer an editable text box. A template whose last verification or provisioning
  failed shows a banner at the top of the page, with a "Retry now" button that retries straight away instead of
  waiting for the back-off.
* The list of agent templates shows each template as a card, with its description, labels, operating system, image,
  VM size, location and status, and why it is failing when it is.
* The templates can be reordered from the list, by dragging them or from their menus. Agents come from the first
  template that has the job's label and can provision, so the order says which templates are fallbacks.
* "Verify template" has its own section at the end of the page.
* An empty initialization script offers sample scripts, the same ones as in `docs/init-scripts`.
* More settings are checked while you fill in the form: domain join without a domain or credentials,
  auto-logon with SSH key admin credentials, the agent service account without an initialization script,
  Entra storage authentication without a user assigned managed identity,
  and a cloud without Azure credentials. The inbound launch method warns when the Jenkins URL or the inbound
  agent TCP port is not set.
* The number of executors and the VM limit only accept numbers.
* The OS disk is one setting, **Managed disk** or **Ephemeral disk on the VM host**, each with only its own
  settings: the disk type for a managed disk, the placement for an ephemeral one, and the size for both. The disk
  type was shown, and did nothing, for an ephemeral OS disk.
* The security type is one setting, **Standard**, **Trusted launch** or **Confidential VM**, the last with its
  confidential encryption. It replaces the "Use Trusted Launch" checkbox and "Use a confidential VM", which could
  both be ticked although a VM has only one security type.
* "Enable user assigned managed identity" keeps its resource ID with it, and the system assigned identity can still
  be enabled alongside it.

### Built-in images now use more of their settings

Before, templates using a built-in image ignored some settings and used fixed values instead:

| Setting                                    | Value used for built-in images before |
|--------------------------------------------|---------------------------------------|
| Number of executors                        | 1                                     |
| JVM options                                | none                                  |
| Run initialization script as root (Linux)  | yes                                   |
| Don't use VM if initialization script fails | yes                                  |

These settings now apply to built-in images too.

* **Configuration saved through the UI** (`config.xml`) is migrated when Jenkins starts: these settings are set to
  the values that were used before, so existing templates behave the same.
* **Configuration as Code** is not migrated. A built-in image template in YAML that sets, for example,
  `noOfParallelJobs: 2` or `jvmOptions` will start using those values. The migration script below resets
  them to the values that were used before, unless you pass `--apply-built-in-image-settings`.
  Leaving a setting out also counts: a built-in image template without `doNotUseMachineIfInitFails` now gets
  `false`, so VMs whose initialization script fails are kept. Set `doNotUseMachineIfInitFails: true`, or run
  the script, which adds it.

"Disable template" already applied to built-in images, and they are still always launched over SSH.

### Built-in images: Ubuntu 26.04 added, Ubuntu 20.04 and Windows Server 2016 removed

* Ubuntu 26.04 LTS is offered, and is the default for new templates.
* Ubuntu 20.04 is out of standard support, and the built-in image could no longer install Java 25 on it. It is no
  longer offered: templates using it, in `config.xml` or in Configuration as Code, now use Ubuntu 22.04.
* Windows Server 2016 reaches the end of extended support on 12 January 2027 and is no longer offered for new
  templates. Templates that use it keep working, and show it as no longer supported: choose another image.
* `AzureVMTemplateBuilder` now defaults to Ubuntu 26.04 instead of Windows Server 2016.

### Configuration as Code: breaking change

The YAML format has been restructured so that settings which go together are nested together, only the settings
that differ from the defaults need to be written, and an export only contains what was changed.
YAML using the old attributes fails to load: [`migrate-jcasc.py`](#migration-script) converts it.

#### Operating system

Operating system specific settings moved from the template into `operatingSystem`, with either a `linux` or a
`windows` block.

| Before (template attribute)        | After                                                          |
|------------------------------------|----------------------------------------------------------------|
| `osType: "Linux"`                  | `operatingSystem: linux: {}`                                   |
| `osType: "Windows"`                | `operatingSystem: windows: {}`                                 |
| `executeInitScriptAsRoot`          | `operatingSystem: linux: executeInitScriptAsRoot`              |
| `licenseType`                      | `operatingSystem: <linux or windows>: licenseType`             |
| `disableWindowsUpdates`            | `operatingSystem: windows: disableWindowsUpdates`              |
| `autoLogon`                        | `operatingSystem: windows: autoLogon`                          |
| `domainName`                       | `operatingSystem: windows: domainJoin: domainName`             |
| `domainOUPath`                     | `operatingSystem: windows: domainJoin: ouPath`                 |
| `domainJoinCredentialsId`          | `operatingSystem: windows: domainJoin: credentialsId`          |
| `agentServiceCredentialsId`        | `operatingSystem: windows: agentServiceCredentialsId`          |
| `launcher: ssh: preInstallSsh`     | `operatingSystem: windows: preInstallSsh`                      |

Notes:

* For a built-in image the operating system comes from the image. Use the block that matches it.
* `preInstallSsh` defaults to `true` (it defaulted to `false` on the SSH launcher in YAML). It only matters for
  Windows templates that use the SSH launch method with a gallery, managed or VHD image: built-in and marketplace
  images always get OpenSSH installed.
* `executeInitScriptAsRoot` defaults to `true`.
* Domain join settings without a `domainName` were not used, so the script drops them.
* `executeInitScriptAsRoot` used to default to `false` for custom images, so the script writes `false` when it was
  not set. Built-in images always ran it as root.
* A template whose `imageTopLevelType`, `builtInImage` or `osType` is a variable (`${...}`) is left unchanged by the
  script, as its operating system is only known when JCasC loads the file: migrate it by hand.
* `licenseType` must suit the operating system: `Windows_Client` or `Windows_Server` for Windows, a RHEL or SLES
  type for Linux, or `None`.

#### Image, storage account, resource group and retention

The image settings are replaced by one `image`, with a block for each kind of image. The storage account of a
template and the resource group of a cloud work the same way: `new` or `existing`.

| Before                                                                 | After                                                        |
|------------------------------------------------------------------------|--------------------------------------------------------------|
| `imageTopLevelType: "basic"`, `builtInImage`                           | `image: builtIn: name`                                       |
| `installGit`, `installMaven`, `installDocker`, `installQemu`           | `image: builtIn: installGit`, ...                            |
| `imageTopLevelType: "advanced"`, `imageReference: publisher/offer/sku/version` | `image: marketplace: publisher/offer/sku/version`    |
| `imageReference: galleryName/galleryImageDefinition/galleryImageVersion` | `image: gallery: galleryName/definition/version`           |
| `imageReference: galleryResourceGroup/gallerySubscriptionId/galleryImageSpecialized` | `image: gallery: resourceGroup/subscriptionId/specialized` |
| `imageReference: id`                                                   | `image: managed: id`                                         |
| `imageReference: uri`                                                  | `image: vhd: uri`                                            |
| `storageAccountNameReferenceType: "new"`, `newStorageAccountName`, `useEntraIdForStorageAccount` | `storageAccount: new: name` (optional, generated if left out), `useEntraId` |
| `storageAccountNameReferenceType: "existing"`, `existingStorageAccountName`, `useEntraIdForStorageAccount` | `storageAccount: existing: name`, `useEntraId` |
| `osDiskStorageAccountType`, `osDiskSize`                               | `osDisk: managed: storageAccountType`, `size`                |
| `ephemeralOSDisk: true`, `osDiskSize`                                  | `osDisk: ephemeral: size`, and `placement`, such as `"NvmeDisk"` |
| `ephemeralOSDisk: placement` (1150), `osDiskSize`                      | `osDisk: ephemeral: placement`, `size`                       |
| `ephemeralOSDisk: false`                                               | left out, or `osDisk: managed`                               |
| data disk `storageAccountType: "Standard_LRS"`, `"StandardSSD_LRS"` or `"Premium_LRS"`, `diskCache` | `diskType: standardHDD`, `standardSSD` or `premiumSSD`, with `diskCache` |
| data disk `storageAccountType: "StandardSSD_ZRS"` or `"Premium_ZRS"`, `diskCache` | `diskType: standardSSD` or `premiumSSD`, with `diskCache` and `zoneRedundant: true` |
| data disk `storageAccountType: "PremiumV2_LRS"` or `"UltraSSD_LRS"`, `iops`, `throughputMBps` | `diskType: premiumSSDv2` or `ultraDisk`, with `iops`, `throughputMBps` |
| `initScript: "..."`                                                   | `initScript: inline: script`; or `initScript: remote: url`, `credentialsId` to fetch it |
| `trustedLaunch: true`                                                  | `securityType: trustedLaunch`                                |
| `confidentialVM: securityEncryptionType` (1150), with or without `trustedLaunch` | `securityType: confidentialVM: securityEncryptionType`, or `securityType: confidentialVM` |
| `trustedLaunch: false`                                                 | left out, or `securityType: standard`                        |
| `enableUAMI: true`, `uamiID`                                           | `userAssignedIdentity: id`                                   |
| `enableUAMI: false`                                                    | left out                                                     |
| cloud `resourceGroupReferenceType: "new"`, `newResourceGroupName`     | cloud `resourceGroup: new: name`                             |
| cloud `resourceGroupReferenceType: "existing"`, `existingResourceGroupName` | cloud `resourceGroup: existing: name`                  |
| `retentionStrategy: azureVMCloudRetentionStrategy`                    | `retentionStrategy: idle` (the old name still works)         |
| `retentionStrategy: azureVMCloudPool`                                  | `retentionStrategy: pool` (the old name still works)         |
| `retentionStrategy: azureVMCloudOnce`                                  | `retentionStrategy: once` (the old name still works)         |

#### Required settings and defaults

A cloud needs `name` and `azureCredentialsId`. A template needs `templateName`, `location`, `virtualMachineSize`,
`credentialsId` and `image`; everything else has a default, which is not exported:

| Setting                      | Default                                                    | Before, when left out                |
|------------------------------|------------------------------------------------------------|--------------------------------------|
| `launcher`                   | `ssh`                                                      | none, the template could not launch  |
| `image: builtIn: name`       | `Ubuntu 26.04 LTS`                                         |                                      |
| `image: ...: version`        | `latest`                                                   |                                      |
| `storageAccount`             | `new`, with a name generated from the resource group and template, which is then kept and exported, so renaming the template keeps its account | the same |
| `storageAccountType`         | `Standard_LRS`                                             | none                                 |
| `availabilityType`           | `none`                                                     | none                                 |
| `noOfParallelJobs`           | `1`                                                        | `1`                                  |
| `usageMode`                  | `NORMAL`                                                   | none                                 |
| `javaPath`                   | `java`                                                     | `java`                               |
| `retentionStrategy`          | `idle`, deleting agents idle for 60 minutes                | agents were kept when idle           |
| `doNotUseMachineIfInitFails` | `true`                                                     | `false`                              |
| `maximumDeploymentSize`      | `10`                                                       | `0`, no limit                        |
| cloud `resourceGroup`        | `new`, named `jenkins`                                     | the same                             |
| cloud `maxVirtualMachinesLimit` | `10`                                                    | the same                             |
| cloud `deploymentTimeout`    | `1200` seconds                                             | the same                             |

The script writes the last three template settings with their old value when they were left out, so behaviour
does not change.

#### Example

Before:

```yaml
vmTemplates:
  - templateName: "windows"
    imageTopLevelType: "advanced"
    imageReference:
      id: "/subscriptions/.../images/windows-agent"
    osType: "Windows"
    launcher:
      ssh:
        preInstallSsh: true
    disableWindowsUpdates: true
    domainName: "example.com"
    domainJoinCredentialsId: "domain-join"
    executeInitScriptAsRoot: true
```

After:

```yaml
vmTemplates:
  - templateName: "windows"
    image:
      managed:
        id: "/subscriptions/.../images/windows-agent"
    operatingSystem:
      windows:
        preInstallSsh: true
        disableWindowsUpdates: true
        domainJoin:
          domainName: "example.com"
          credentialsId: "domain-join"
```

### Migration script

[`migrate-jcasc.py`](migrate-jcasc.py) rewrites a JCasC YAML file to the new format:

```sh
pip install ruamel.yaml   # keeps comments and ordering; PyYAML also works but drops comments
python3 migrate-jcasc.py jenkins.yaml > jenkins.migrated.yaml
# or
python3 migrate-jcasc.py --in-place jenkins.yaml
```

It changes the Azure VM clouds (`jenkins.clouds[].azureVM`): their resource group becomes `resourceGroup`, and for
each template it:

* moves the operating system specific settings into `operatingSystem`, using the built-in image or `osType` to
  pick Linux or Windows;
* moves `preInstallSsh` from the SSH launcher to the Windows settings, keeping its previous value;
* drops settings for the other operating system, which were never used;
* for built-in images, resets the settings they used to ignore to the values that were used, so behaviour does not
  change. Pass `--apply-built-in-image-settings` to keep the configured values and start using them;
* replaces the image settings with `image` and the storage account settings with `storageAccount`, dropping the
  image settings that did not apply to the kind of image (for example an `imageReference` next to a built-in image);
* replaces `ephemeralOSDisk`, `osDiskSize` and `osDiskStorageAccountType` with `osDisk`, also in templates already
  in the new format, such as those written for 1150. An ephemeral OS disk has no disk type, so its
  `osDiskStorageAccountType` is dropped;
* replaces `trustedLaunch` and `confidentialVM` with `securityType`, dropping `trustedLaunch` next to a confidential
  VM, which has secure boot and a vTPM already, and `enableUAMI` and `uamiID` with `userAssignedIdentity`;
* renames the retention strategies to `idle`, `pool` and `once`;
* writes `retentionStrategy`, `doNotUseMachineIfInitFails` and `maximumDeploymentSize` with the value that was used
  when they were left out, as their defaults changed.

Without `storageAccountNameReferenceType` or `resourceGroupReferenceType`, it uses whichever name is set, like the
plugin did. Templates already in the new format (with `image`) keep their operating system and image settings as
they are, and templates and clouds are left unchanged where a variable decides the image, storage account or resource group: `imageTopLevelType`, `builtInImage`, `osType`,
`storageAccountNameReferenceType`, `resourceGroupReferenceType`, the `uri`, `id` or `galleryName` of
`imageReference`, or, without a reference type, the new or existing storage account or resource group name. Migrate
those by hand.

It leaves settings that now have a default as they are: remove them if you like, an export leaves them out.
Running it on a file it has already migrated changes nothing.

It reports each change on standard error. Review the result before using it.

Alternatively, upgrade the plugin, check the templates in the UI and
[export the configuration](https://github.com/jenkinsci/configuration-as-code-plugin/blob/master/docs/features/configExport.md).

### Java API

For scripts and plugins using the Java API:

* The `AzureVMAgentTemplate` constructor only takes the required settings: `templateName`, `location`,
  `virtualMachineSize`, `credentialsId` and an `AzureImage` (`BuiltInImage`, `MarketplaceImage`, `GalleryImage`,
  `ManagedImage` or `VhdImage` in `com.microsoft.azure.vmagent.image`). Everything else has a setter. The
  operating system follows a built-in image; for other images set it with
  `setOperatingSystem(new LinuxOSConfiguration())` or `setOperatingSystem(new WindowsOSConfiguration())`.
* The `AzureVMCloud` constructor takes the name, credentials and an `AzureResourceGroup` (`NewResourceGroup` or
  `ExistingResourceGroup` in `com.microsoft.azure.vmagent.resources`). The old constructor is deprecated.
* Image settings are set with `setImage`, the storage account with `setStorageAccount(new NewStorageAccount(...))`
  or `ExistingStorageAccount`.
* The template keeps its storage account and the cloud its resource group, and `getStorageAccount` and
  `getResourceGroup` return them: check their class, for example `cloud.isNewResourceGroup()` or
  `template.getStorageAccount() instanceof ExistingStorageAccount`. `getStorageAccountName` and
  `getResourceGroupName` still exist. The template's `getStorageAccountNameReferenceType`,
  `getNewStorageAccountName`, `getExistingStorageAccountName`, `setUseEntraIdForStorageAccount`,
  `getResourceGroupReferenceType` and the static `getStorageAccountName(...)` were removed, as were the cloud's
  `getResourceGroupReferenceType`, `getNewResourceGroupName`, `getExistingResourceGroupName`,
  `isResourceGroupReferenceTypeEquals` and the static `resourceGroup(...)` and `getResourceGroupName(...)`.
  `isUseEntraIdForStorageAccount` still exists, and reads the storage account.
* The template keeps its image, and `getImage` returns it: check its class, for example
  `template.getImage() instanceof GalleryImage`, and read its settings from it. `getImageReference`,
  `getImageTopLevelType`, `isTopLevelType`, `getBuiltInImage`, `setBuiltInImage`, `isInstallGit` and the other
  `isInstall...` and `setInstall...` methods were removed, along with `AzureVMAgentTemplate.ImageReferenceTypeClass`
  and the `ImageReferenceType` enum.
* The template setters for the settings listed above were removed; set them on the operating system
  configuration. The getters still exist on the template and return the value for the operating system the
  agents run, or the default for the other one.
* `setInitScript` takes the source of the script: `new InlineInitScript(script)`, or `new UrlInitScript(url)`
  (in `com.microsoft.azure.vmagent.initscript`) to fetch it, and `getInitScript` returns it.
  `getInlineInitScript` returns a script kept in the template.
* The OS disk is set with `setOsDisk(new ManagedOSDisk())` or `setOsDisk(new EphemeralOSDisk())`, in
  `com.microsoft.azure.vmagent.osdisk`, which replace `setOsDiskSize`, `setOsDiskStorageAccountType` and
  `setEphemeralOSDisk`. `EphemeralOSDisk` moved to that package. `getOsDiskSize`, `getOsDiskStorageAccountType`
  and `getEphemeralOSDisk` still exist on the template.
* The security type is set with `setSecurityType(new TrustedLaunch())` or `new ConfidentialVM()`, in
  `com.microsoft.azure.vmagent.security`, and `getSecurityType` returns it, null for a standard VM. They replace
  `isTrustedLaunch`, `setTrustedLaunch`, `getConfidentialVM` and `setConfidentialVM`. `ConfidentialVM` moved to
  that package.
* The user assigned managed identity is set with `setUserAssignedIdentity(new UserAssignedIdentity(id))`, in
  `com.microsoft.azure.vmagent.identity`, and `getUserAssignedIdentity` returns it, null for none. They replace
  `isEnableUAMI`, `setEnableUAMI`, `getUamiID` and `setUamiID`; `getUserAssignedIdentityId` returns its resource ID.
  The builders' `withEnableUAMI` and `withGetUamiID` work as before.
* `AzureSSHLauncher.setPreInstallSsh` is deprecated and no longer used: use `WindowsOSConfiguration.setPreInstallSsh`.
* The builders in `com.microsoft.azure.vmagent.builders` work as before, and `AdvancedImageBuilder.withImage` takes
  any `AzureImage`. `AdvancedImage.getImage` returns the image, and replaces `getImageReferenceType`, `getImageId`,
  `getImagePublisher`, `getImageOffer`, `getImageSku`, `getImageVersion` and the `getGallery...` getters.
  Copying a template with `addNewAdvancedImageLike` now keeps a gallery image.
  `AzureVMTemplateBuilder.withStorageAccount` and `AzureVMCloudBuilder.withResourceGroup` take the describable,
  and copying a template now keeps whether its storage account uses Entra ID.

### Downgrading

After a template is saved in the new format, older versions of the plugin do not read its operating system
specific settings, its image, its storage account, its security type, its user assigned managed identity or the
cloud's resource group. Agents keep a copy of their template in `$JENKINS_HOME/nodes/<agent>/config.xml`, saved in
the new format too, so restoring the global `config.xml` is not enough. Back up the whole `$JENKINS_HOME`, or at
least `config.xml` and the `nodes` directory, before upgrading if you might need to downgrade, and restore both
together.
