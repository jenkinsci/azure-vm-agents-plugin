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
* The list of agent templates shows each template's labels, operating system, image and status.
* "Verify template" has its own section at the end of the page.
* An empty initialization script offers sample scripts, the same ones as in `docs/init-scripts`.
* More settings are checked while you fill in the form: domain join without a domain or credentials,
  auto-logon with SSH key admin credentials, the agent service account without an initialization script,
  ephemeral OS disks with unmanaged disks, Entra storage authentication without a user assigned managed identity,
  and a cloud without Azure credentials. The inbound launch method warns when the Jenkins URL or the inbound
  agent TCP port is not set.
* The number of executors and the VM limit only accept numbers, and "OS disk storage account type" is now
  "OS disk type".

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

Operating system specific settings moved from the template into `operatingSystem`, with either a `linux` or a
`windows` block. YAML using the old attributes fails to load.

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
    imageTopLevelType: "advanced"
    imageReference:
      id: "/subscriptions/.../images/windows-agent"
    launcher: "ssh"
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

It finds every `vmTemplates` list in the file and, for each template:

* moves the operating system specific settings into `operatingSystem`, using the built-in image or `osType` to
  pick Linux or Windows;
* moves `preInstallSsh` from the SSH launcher to the Windows settings, keeping its previous value;
* drops settings for the other operating system, which were never used;
* for built-in images, resets the settings they used to ignore to the values that were used, so behaviour does not
  change. Pass `--apply-built-in-image-settings` to keep the configured values and start using them.

It reports each change on standard error. Review the result before using it.

Alternatively, upgrade the plugin, check the templates in the UI and
[export the configuration](https://github.com/jenkinsci/configuration-as-code-plugin/blob/master/docs/features/configExport.md).

### Java API

For scripts and plugins using the Java API:

* The `AzureVMAgentTemplate` constructor no longer takes `osType` or `executeInitScriptAsRoot`. Set them with
  `setOperatingSystem(new LinuxOSConfiguration())` or `setOperatingSystem(new WindowsOSConfiguration())`.
* The template setters for the settings listed above were removed; set them on the operating system
  configuration. The getters still exist on the template and return the value for the operating system the
  agents run, or the default for the other one.
* `AzureSSHLauncher.setPreInstallSsh` is deprecated and no longer used: use `WindowsOSConfiguration.setPreInstallSsh`.
* The builders in `com.microsoft.azure.vmagent.builders` work as before.

### Downgrading

After a template is saved in the new format, older versions of the plugin do not read its operating system
specific settings. Back up `$JENKINS_HOME/config.xml` before upgrading if you might need to downgrade.
