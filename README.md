# Azure VM Agents Plugin

A Jenkins Plugin to create Jenkins agents in Azure Virtual Machines (via Azure ARM template).

Supports creating Windows and Linux agents.

## How to Install

You can install/update this plugin in the Jenkins update center (Manage Jenkins -> Plugins -> Available plugins, search Azure VM Agents).

## Prerequisites

To use this plugin to create VM agents, first you need to have an Azure Service Principal in your Jenkins instance.

1. Create an Azure Service Principal through [Azure CLI](https://docs.microsoft.com/en-us/cli/azure/create-an-azure-service-principal-azure-cli?toc=%2fazure%2fazure-resource-manager%2ftoc.json) or [Azure portal](https://docs.microsoft.com/en-us/azure/azure-resource-manager/resource-group-create-service-principal-portal).
   * Managed identity is also supported, you can create a managed identity and assign it to the Jenkins controller.
2. Open Jenkins dashboard, go to Credentials, add a new Azure Service Principal with the credential information you just created.

## Configure the Plugin

### Add a New Azure VM Agents Cloud
1. Click Manage Jenkins -> Clouds -> click "New cloud".
2. Provide a name for the cloud
3. Select type "Azure VM Agents"
4. Click "Create"
5. Select an existing credential from the Azure credentials dropdown or add a new "Azure Service Principal" credential
6. Either select create new resource group or Use existing
7. Click on “Verify configuration” to make sure that the profile configuration is done correctly.
8. Save and continue with the template configuration (See instructions below).

### Add a New Azure VM Agent Template
1. Click "Agent templates" in the side panel
2. Click "Add an agent template"
3. Provide a name for your new template.
4. Click "Create"

The template page is split into sections, which are also linked from the side panel:

* **General**: description, labels, usage, number of executors and a limit on the number of agents.
  Labels are used by jobs to select which agents run them, so give the template a meaningful label, e.g. "windows" or "linux".
  When several templates have a label, agents come from the first one in the list that can create them. A template is
  skipped while it is disabled, at its limit, or waiting to retry after a failed deployment. So a later template with
  the same label, in another region or with another VM size, is a fallback, and work that the first cannot take goes
  to the next.
  When Azure has no capacity for a template (`AllocationFailed`, `ZonalAllocationFailed`, `SkuNotAvailable`,
  `OverconstrainedAllocationRequest` or `OverconstrainedZonalAllocationRequest`, which spot VMs get too), the agent
  that failed is asked for again straight away from the next template, and the template is skipped for 10 minutes,
  which its status shows, then tried again. Other failures are retried as before, after a delay that grows with each
  failure.
  The usage option is either:
  * "Use this node as much as possible": Jenkins may run any job on the agent as long as it is available.
  * "Only build jobs with label expressions matching this node": Jenkins only builds a project on this node when that project is restricted to it with a label expression.
    This allows an agent to be reserved for certain kinds of jobs.
* **Image**: either a **Built-in image**, a Windows Server or Ubuntu version with Java and optionally Git, Maven, Docker and QEMU installed,
  or a **Custom image**, see [Use a Custom VM Image](#use-a-custom-vm-image).
* **Operating system**: Linux or Windows. Only the settings for the selected operating system are shown.
  For a built-in image it is selected for you.
* **Virtual machine**: region, size, availability options, spot instances, trusted launch or
  [confidential VMs](#run-agents-as-confidential-vms), encryption at host, boot diagnostics and tags.
  Boot diagnostics, off by default, keep each VM's serial console log and a screenshot in storage Azure manages, so
  when a VM fails to provision or boot you can see why under *Help > Boot diagnostics* of the VM in the Azure portal.
  A spot agent that Azure evicts is removed as soon as it goes offline, so Pipeline builds can retry on another agent
  straight away with `retry(count: 2, conditions: [agent()])`.
  To use regular VMs when spot ones cannot be created, add a second template with the same label without a spot
  instance, see the fallback above.
* **Storage**: the storage account, disk type, OS disk and data disks.
  If you choose to create a new storage account but leave the name blank the plugin will generate a name for you.
  Managed disks are recommended.
  A data disk can start as a copy of a snapshot or managed disk, such as one with Maven, Gradle or npm caches, Docker
  images or tools already on it, so that builds don't download them first: enter its resource ID as the disk's source.
  Each agent gets its own copy, deleted with the agent. The snapshot must be in the same region as the agents, and the
  cloud's credentials need the [Reader](https://learn.microsoft.com/en-us/azure/role-based-access-control/built-in-roles/general#reader)
  role on it (or its resource group). Set the disk size to 0 to keep the snapshot's size; a larger size grows the disk,
  a smaller one fails. The copy is created as its own disk before the VM, so the agents can't use an availability zone
  chosen by Azure, and Premium SSD v2 and Ultra copies need a specific zone.
* **Networking**: virtual network, subnet and network security group.
  Select a network security group that allows SSH (22) from the controller to the agent, unless one is configured on the subnet.
* **Managed identity**: system or user assigned managed identities for the VM.
* **Agent connection**: the admin credentials, either an "SSH Username with private key" or a "Username with password" credential,
  the agent workspace, and Java and JVM options.
* **Startup and shutdown**: scripts run when the VM is created and before it is deleted.
* **Retention**: when agents are deleted.
  * Idle Retention Strategy. You can specify the retention time in minutes. This defines the number of minutes Jenkins can wait before automatically deleting an idle agent. Specify 0 if you do not want idle agents to be deleted automatically.
  * Pool Retention Strategy. This retention strategy help you to maintain amount of agents in a specific number. You can specify the retention time in hour and the pool size.
  * Once Retention Strategy. This retention strategy make sure to use one agent only once.
  * Scheduled minimum agents, available with every retention strategy. Keeps a minimum number of agents during weekly
    time windows, such as working hours, so that builds do not wait for virtual machines to be created. With the idle
    strategy agents are created up to the minimum and are not deleted for being idle while there are no more; with the
    pool strategy the minimum raises the pool size; with the once strategy it is the number of unused agents kept
    ready. Each window has days (such as `Mon-Fri`), a start and end time (`HH:mm`, a window may end after midnight)
    and an optional time zone, the controller's by default. When several windows are open, the largest minimum
    applies. With the pool strategy and a maximum number of virtual machines, set the idle termination of extra agents
    so that agents above the pool size are deleted after a window closes.
  * Maximum builds per agent, for the idle and pool strategies. An agent that has accepted this many builds stops
    accepting more and is deleted once they finish, so that agents are replaced regularly with fresh VMs.
  * Maximum agent age, for the idle strategy; the pool strategy has its retention time. An agent older than this stops
    accepting builds and is deleted once they finish.

  If you change your cloud name, template name or most of the parameters (e.g. Region, Image), we will delete the existing agents at once and provision the new one according to your new template.
  But if you only change your Retention Time or Pool Size, we will only scale in, scale out or do nothing for you.

Click Verify Template to make sure all your configurations are correct, then Save.

### Run Jenkins Jobs on Azure VM Agents
After you configured an Azure VM agent template, when you run a new Jenkins job, Jenkins will automatically provision a new Azure VM only if there is no executor available.

A more common scenario is you want to restrict some jobs to always be running on a particular VM agent instead of Jenkins controller. To achieve that:
1. Open your Jenkins project, under General, check "Restrict where this project can be run".
2. In Label Expression, fill in the label you assigned to your VM template.
3. Save and run the job, you'll see your job is running on the VM agent even if Jenkins controller is free.

For how to select agent in pipeline, refer to this [doc](https://jenkins.io/doc/book/pipeline/syntax/#agent).

## Use a Custom VM Image
The built-in image only has a clean Windows or Ubuntu OS and some tools like Git and Maven installed, in some cases, you may want to have more customization on the image. To use a custom image:
1. In the Image section, select "Custom image".
2. Choose the image source:
   * Marketplace image: provide the publisher, offer, sku and version. You can get the publisher, offer and sku by looking at the ARM template of that image.
   * Gallery image: an image from an Azure Compute Gallery.
   * Managed image: the resource ID of a managed image.
   * VHD URI: a generalized VHD in a storage account in the same region. It is made into a managed image when agents are deployed.
3. For the launch method, select SSH or inbound.
4. In the Operating system section, select the operating system of the image.
   * For Windows agents launched over SSH, keep "Install OpenSSH on first boot" checked, unless the image comes with an SSH server.

   We recommend to use SSH rather than connecting it to the controller, it's simpler to setup and get much clearer logs.
   > When using the Inbound agent launch option, ensure the following:
   > * Jenkins URL (Manage Jenkins -> Configure System -> Jenkins Location)
   > * The URL needs to be reachable by the Azure agent, so make sure to configure any relevant firewall rules accordingly.
   > * TCP port for Inbound agents (Manage Jenkins -> Configure Global Security -> Enable security -> TCP port for inbound agents).
   > * The TCP port needs to be reachable from the Azure agent launched with connecting to the controller. It is recommended to use a fixed port so that any necessary firewall exceptions can be made.
   >
   > If the Jenkins controller is running on Azure, then open an endpoint for "TCP port for Inbound agents" and,
   > in case of Windows, add the necessary firewall rules inside virtual machine (Run -> firewall.cpl).

5. For the Initialization Script, you can provide a script that will be executed after the VM is provisioned. This allows to install any app/tool you need on the agent. You need to at least install Java if the image does not have Java pre-installed.
   We have provided sample scripts. See more details in the help for 'Initialization script'

   Choose **Inline script** to keep the script in the template, or **Script from a URL** to fetch it over HTTPS for each deployment, so that it can be kept and reviewed in source control. For a file in GitHub, use its raw URL, such as `https://raw.githubusercontent.com/my-org/agent-scripts/main/init.sh`, with a secret text credential holding a token that can read the repository. Jenkins fetches the script and sends it to the agents, so they need no access to the URL. Other plugins can add sources. In configuration as code:
   ```yaml
   initScript:
     remote:
       url: "https://raw.githubusercontent.com/my-org/agent-scripts/main/init.sh"
       credentialsId: "github-token"
   ```

   For more details about how to prepare custom images, refer to the below links:
   * [Capture Windows Image](http://azure.microsoft.com/en-us/documentation/articles/virtual-machines-capture-image-windows-server/)
   * [Capture Linux Image](http://azure.microsoft.com/en-us/documentation/articles/virtual-machines-linux-capture-image/)

   Init script should finish in 20 minutes (this time can be configured in Deployment Timeout setting of Azure Profile Configuration). It's not recommended to run complex init script, if the init script is expected to take a long time to complete, it is recommended to use a custom-prepared image.

### Join Windows Agents to an Active Directory Domain
The plugin can join Windows agents to an Active Directory domain while provisioning the VM.
In the agent template, select **Windows** as the operating system, then tick **Join an Active Directory domain**:
1. Specify the **Domain to join**, for example `domain.com`.
2. Select the **Credentials** using a username and password credential, for example `DOMAIN\domain-join-user` or `domain-join-user@domain.com`. This account must have the permissions to join computers to the domain and create computer accounts in the selected OU.
3. Specify the optional **Organizational unit** using a distinguished name, for example `OU=Example,DC=domain,DC=com`.

The VM's virtual network must use DNS servers that can resolve the domain controllers. The OU must already exist. Domain joining restarts the VM once before the agent service starts.

To run the agent as a domain account, also configure **Run inbound agent service as** (see below) with a separate account from the domain join account.

### Run the Windows Inbound Agent Service as a Specific Account
By default, the Windows inbound agent service runs as SYSTEM. Select **Run inbound agent service as** in the Windows operating system settings of the agent template to run it as another account instead. This works with or without domain join:
* **Domain account:** an existing AD account such as `DOMAIN\user` or `user@domain.com`. The VM must be joined to the domain.
* **Local account:** such as `user`. No domain join is needed. If the account does not exist in the image, the sample script creates it with the credential's password.

This option requires a Windows template using the inbound launcher with an initialization script. The inbound launcher is only available for custom images. Use the sample [Windows inbound agent initialization script](docs/init-scripts/windows-inbound-agent.ps1). The plugin passes the account credentials securely to the initialization script, which configures the agent service to run as that account and grants it write access to the configured agent workspace.

The agent service no longer runs as SYSTEM, so builds only have the permissions of the configured account. Your initialization script must grant the account any additional permissions your builds need, such as local group membership (for example Administrators), access to other folders, or rights to install software. The sample script only grants "Log on as a service" and write access to the agent and workspace folders.

### Run Windows Agents in an Interactive Desktop Session
Some builds, such as UI tests, need an interactive desktop session. Select **Enable auto-logon** in the Windows operating system settings of the agent template so the VM automatically logs on as the admin user. This requires username/password admin credentials and a generalized image.

Optionally, set an **Auto-logon script**. It runs once at first logon in the admin user's desktop session and receives the Jenkins URL, agent name and agent secret as arguments. With the inbound launch method, use it to start the agent on the desktop; see the sample [Windows auto-logon script](docs/init-scripts/windows-inbound-agent-autologon.ps1), which registers a scheduled task so the agent reconnects after a reboot. In that case the Init Script can still be used for setup, such as installing Java, but must not start the agent.

Note:
* The Init Script and the Auto-logon script are not guaranteed to run in order; logon can happen while the Init Script is still running. If the Auto-logon script depends on the Init Script's setup, it must wait for it, for example by polling for a marker file the Init Script writes when it finishes.
* The plugin does not track the Auto-logon script's result. If it fails, provisioning still succeeds and nothing is reported to Jenkins; an inbound agent just never connects. Log to a file on the VM to troubleshoot.

## Run Agents as Confidential VMs
For builds that handle regulated code or signing keys, select **Use a confidential VM** in the **Virtual machine** section of the template. The agents are then [Azure confidential VMs](https://learn.microsoft.com/en-us/azure/confidential-computing/confidential-vm-overview), whose memory is encrypted by the processor (AMD SEV-SNP or Intel TDX), with secure boot and a vTPM. A confidential VM replaces trusted launch, so untick **Use Trusted Launch**.

Choose what is encrypted with a key bound to the VM's vTPM:
* **VM guest state only** (`VMGuestStateOnly`, the default): the vTPM and UEFI state. The OS disk is encrypted at rest as usual. It can be used with an ephemeral OS disk.
* **OS disk and VM guest state** (`DiskWithVMGuestState`): the OS disk too, before the VM first boots. It needs a managed OS disk. To use your own key, set the template's disk encryption set to one of type `ConfidentialVmEncryptedWithCustomerKey`; it then encrypts only the OS disk, so the template and its image can't have data disks and the image can't be a VHD. Use encryption at host for other disks.

Only some sizes (such as DCasv5, ECasv5, DCesv5 and DCadsv5), regions and images (such as Canonical's `ubuntu-24_04-lts` offer with the `cvm` SKU) support confidential VMs. The plugin doesn't check them; Azure refuses the deployment. Confidential VMs don't support accelerated networking. In configuration as code:
```yaml
confidentialVM:
  securityEncryptionType: "DiskWithVMGuestState"
```
Templates that use `trustedLaunch: true` keep working unchanged.

Turning this on for a template only changes the VMs deployed from then on, and stopped agents that aren't confidential are not started again for it. Agents that are already running keep taking builds with the template's labels until they are deleted, so delete them, or take them offline, before running builds that need a confidential VM.

## Use an Existing Uniform Scale Set
Instead of creating a VM for each agent, a template can take its agents from an existing [virtual machine scale set](https://learn.microsoft.com/en-us/azure/virtual-machine-scale-sets/overview) in Uniform orchestration mode. Scale set extensions, such as the Azure Monitor agent, then apply to the agents.

Create the scale set yourself, with the image, size, network and extensions the agents need. Disable overprovisioning (`--disable-overprovision`) and don't use autoscale on it, as the plugin manages its capacity. Use it for this Jenkins only: the plugin takes the instances that appear while it scales the scale set out as its own, so neither another Jenkins nor anyone else should change its capacity. Its name must also differ from the other scale sets Jenkins uses, as it names the agents. Then select **Use an existing Uniform scale set** in the **Scale set** section of the template and enter its name, and its resource group if it is not the cloud's.

The plugin then:
* increases the capacity of the scale set for new agents, and makes an agent of each instance it added, named after the instance, such as `agents_3`;
* launches SSH agents over SSH to the private IP address of the instance, with the admin credentials of the template;
* starts inbound agents by running the template's init script on the instance with [Run Command](https://learn.microsoft.com/en-us/azure/virtual-machines/run-command-overview), with the Jenkins URL, the agent name and the agent secret as arguments, like the [sample inbound init scripts](docs/init-scripts) take them. The secret is not put in the scale set model. If the init script exits with an error, the agent fails at once, with the end of the script's output, rather than being waited for;
* deletes the instance of an agent when the agent is deleted, and the instances it added that have no agent, such as after Jenkins stopped while provisioning: it records each scale out before it starts, so it finds the instances even if Jenkins stopped before they were known. It never deletes the scale set or instances it didn't add, including those of a scale set deleted and created again under the same name.

The image, operating system, virtual machine, storage, networking and identity settings of the template are not used. Idle agents are deleted rather than stopped, as stopping is not supported for scale set agents. **Verify Template** checks that the scale set exists, can be read with the cloud's credentials, is Uniform and does not overprovision.

## Advanced Configurations
1. Virtual Network Name, Virtual Network Resource Group Name and Subnet name: by default the VM does not belong to any virtual network, you can provide one if you want the VM to be in a virtual network for network security. Please be noted the virtual network must exist.
2. Use private networking only: by default the plugin will create a public IP for the VM so it's public accessible on internet. Check this option if you don't want the public IP to be created.
   > Make VM agent IP private can make the VM more secure, but if you configured to use SSH to launch agent, Jenkins controller needs to be able to access the VM. So in this case you need to also specify virtual network and subnet name so the agent and Jenkins master are in the same subnet.

3. Network Security Group Name: add the VM to a network security group.
4. JVM Options (under Agent connection): specify JVM options.
5. Number of Executors (under General): specify the number concurrent builds that a VM agent can run at the same time.
6. Enabled / Disabled (the toggle at the top of the template page): disable this template temporarily.

## Configure VM Template using configuration-as-code plugin

This plugin can be fully configured by the [Jenkins Configuration as Code plugin](https://github.com/jenkinsci/configuration-as-code-plugin).

Only the settings that differ from the defaults need to be written. For example:

```yaml
jenkins:
  clouds:
    - azureVM:
        name: "azure"
        azureCredentialsId: "azure-credentials"
        resourceGroup:
          existing:
            name: "jenkins-agents"
        vmTemplates:
          - templateName: "linux"
            labels: "linux docker"
            location: "East US"
            virtualMachineSize: "Standard_D2s_v5"
            credentialsId: "agent-admin"
            image:
              builtIn:
                name: "Ubuntu 26.04 LTS"
                installDocker: true
          - templateName: "windows"
            labels: "windows"
            location: "East US"
            virtualMachineSize: "Standard_D4s_v5"
            credentialsId: "agent-admin"
            image:
              gallery:
                resourceGroup: "images"
                galleryName: "agents"
                definition: "windows-agent"
            operatingSystem:
              windows:
                disableWindowsUpdates: true
                domainJoin:
                  domainName: "example.com"
                  credentialsId: "domain-join"
            retentionStrategy:
              pool:
                poolSize: 2
                retentionInHours: 0
                idleTerminationMinutes: 15
                schedules:
                  - days: "Mon-Fri"
                    from: "08:00"
                    to: "18:00"
                    timeZone: "Europe/London"
                    minimumAgents: 6
```

The agents are launched over SSH unless `launcher: inbound` is set. Operating system specific settings are nested
under `operatingSystem`; for a built-in image the operating system comes from the image.

Configuration written for versions before the agent template redesign needs updating, see the
[migration guide](docs/agent-template-migration.md).

Configure the plugin normally first and then [export the configuration](https://github.com/jenkinsci/configuration-as-code-plugin/blob/master/docs/features/configExport.md) and adjust it to your needs.

## Configure VM Template using Groovy Script

It is recommended that you use the `configuration-as-code` plugin for automating the plugin configuration. If you can't do that for some reason then you can use groovy script

See [Configure the plugin with Groovy](docs/configure-with-groovy.md) for more details.

## Permissions

The required permissions depend on which features of the plugin you are using.

The simplest permission to deploy will be 'Contributor' on the resource group that the Virtual Machines are being deployed to.

### Roles required by feature

- **Deploying Virtual Machines**:
  - [Virtual Machine Contributor](https://learn.microsoft.com/en-us/azure/role-based-access-control/built-in-roles/compute#virtual-machine-contributor) to deploy the Virtual Machine
    - On the resource group
  - [Network Contributor](https://learn.microsoft.com/en-us/azure/role-based-access-control/built-in-roles/networking#network-contributor) to deploy the Virtual Network and Public IP Address
    - On the resource group if deploying new resources, or on the Virtual Network if using an existing network and no Public IP addresses
- **Existing Uniform scale sets**:
  - [Virtual Machine Contributor](https://learn.microsoft.com/en-us/azure/role-based-access-control/built-in-roles/compute#virtual-machine-contributor) to change the capacity of the scale set, delete its instances and run the init script on them
    - On the scale set
  - [Reader](https://learn.microsoft.com/en-us/azure/role-based-access-control/built-in-roles/general#reader) on the resource group of the cloud, which the cloud reads to count its agents, also if all of them come from scale sets
- **Uploading file to storage account** - Used by Windows agents and Inbound Agents
  - [Reader and Data Access](https://learn.microsoft.com/en-us/azure/role-based-access-control/built-in-roles/storage#storage-account-contributor) if using Storage account keys (default)
    - On storage account resource
  - [Storage Blob Data Contributor](https://learn.microsoft.com/en-us/azure/role-based-access-control/built-in-roles/storage#storage-blob-data-contributor) if using Azure RBAC
    - On storage account resource
- **Managed Identity**: Used when a managed identity is configured for the template and required when using storage RBAC
  - [Managed Identity Operator](https://learn.microsoft.com/en-us/azure/role-based-access-control/built-in-roles/identity#managed-identity-operator)
    - On the Managed Identity resource
- **Data disks copied from a snapshot or disk**:
  - [Reader](https://learn.microsoft.com/en-us/azure/role-based-access-control/built-in-roles/general#reader)
    - On the snapshot or disk
- **Azure Compute Gallery**: 
  - [Reader](https://learn.microsoft.com/en-us/azure/role-based-access-control/built-in-roles/general#reader)
    - On the VM image definition

## Troubleshooting

### Deployment validation failure

If you can't tell from validation why a deployment does not work you can enable additional logging.

The plugin creates a Jenkins logger called `Azure VM Agent (Auto)`, update that to `FINE` level and re-run the agent provisioning.
The ARM template which is used to deploy resources will now show up.

More information on Jenkins logs can be found in the Jenkins documentation for [Viewing logs](https://www.jenkins.io/doc/book/system-administration/viewing-logs/).

### Jenkins times out connecting to the agent when using a Public IP address

Ensure you've configured a Network Security Group on the subnet that Jenkins is using or selected one in the advanced configuration of the VM template.
