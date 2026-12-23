package com.microsoft.azure.vmagent.scaleset;

import com.azure.core.management.exception.ManagementException;
import com.azure.resourcemanager.AzureResourceManager;
import com.azure.resourcemanager.compute.fluent.models.VirtualMachineScaleSetVMInner;
import com.azure.resourcemanager.compute.models.InstanceViewStatus;
import com.azure.resourcemanager.compute.models.OperatingSystemTypes;
import com.azure.resourcemanager.compute.models.OrchestrationMode;
import com.azure.resourcemanager.compute.models.PowerState;
import com.azure.resourcemanager.compute.models.RunCommandInput;
import com.azure.resourcemanager.compute.models.RunCommandResult;
import com.azure.resourcemanager.compute.models.Sku;
import com.azure.resourcemanager.compute.models.VirtualMachineScaleSet;
import com.azure.resourcemanager.compute.models.VirtualMachineScaleSetUpdate;
import com.azure.resourcemanager.compute.models.VirtualMachineScaleSetVM;
import com.azure.resourcemanager.network.models.VirtualMachineScaleSetNetworkInterface;
import com.microsoft.azure.vmagent.Messages;
import com.microsoft.azure.vmagent.exceptions.AzureCloudException;
import edu.umd.cs.findbugs.annotations.CheckForNull;
import hudson.Util;
import java.net.HttpURLConnection;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import java.util.logging.Level;
import java.util.logging.Logger;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.kohsuke.accmod.Restricted;
import org.kohsuke.accmod.restrictions.NoExternalUse;

/**
 * The Azure calls for agents on the instances of an existing Uniform scale set.
 *
 * <p>Nothing here creates, changes or deletes the scale set itself, other than its capacity.
 */
@Restricted(NoExternalUse.class)
public class ScaleSetService {

    private static final Logger LOGGER = Logger.getLogger(ScaleSetService.class.getName());

    /** One scale out at a time for each scale set, so that two never claim the same new instances. */
    private static final Map<String, ReentrantLock> SCALE_OUT_LOCKS = new ConcurrentHashMap<>();

    private static final String DELETING = "Deleting";

    private final AzureResourceManager azureClient;

    private static final Duration SETTLE_POLL = Duration.ofSeconds(10);

    /** How often a scale out checks whether Azure has finished changing the scale set. */
    private Duration settlePoll = SETTLE_POLL;

    public ScaleSetService(AzureResourceManager azureClient) {
        this.azureClient = azureClient;
    }

    /**
     * Adds instances to the scale set by increasing its capacity, and finds the instances that were added.
     *
     * <p>Scale outs of the same scale set run one at a time, and the instances are found by comparing the IDs of the
     * instances' VMs before and after, so two never claim the same instance: Azure can give a new instance the
     * instance ID of one deleted meanwhile, but not its VM ID. More instances than asked for can be found, for
     * example when an instance was deleted while scaling out, which Azure then replaces.
     *
     * @param resourceGroup  the resource group of the scale set
     * @param name           the name of the scale set
     * @param count          how many instances to add
     * @param timeout        how long to wait for the scale out
     * @param onNewInstances given the instances that were added as soon as they are known, also when the scale out
     *                       failed, so that they can be recorded before anything else happens
     * @return the instances that were added, by instance ID
     * @throws AzureCloudException if the scale out failed
     */
    public List<ScaleSetInstance> scaleOut(String resourceGroup, String name, int count, Duration timeout,
                                           Consumer<List<ScaleSetInstance>> onNewInstances)
            throws AzureCloudException {
        return scaleOut(resourceGroup, name, count, timeout, (scaleSetId, before) -> { }, onNewInstances);
    }

    /**
     * @param onStarting given the unique ID of the scale set and the VM IDs of its instances just before its capacity
     *                   is changed, so that the scale out can be recorded, and the instances it adds found again if
     *                   Jenkins stops before they are known; if it throws, the capacity is not changed
     * @see #scaleOut(String, String, int, Duration, Consumer)
     */
    public List<ScaleSetInstance> scaleOut(String resourceGroup, String name, int count, Duration timeout,
                                           BiConsumer<String, Set<String>> onStarting,
                                           Consumer<List<ScaleSetInstance>> onNewInstances)
            throws AzureCloudException {
        ReentrantLock lock = scaleOutLock(resourceGroup, name);
        lock.lock();
        try {
            VirtualMachineScaleSet scaleSet;
            Set<String> before;
            try {
                scaleSet = whenSettled(resourceGroup, name, timeout);
                before = vmIds(scaleSet.virtualMachines().list());
            } catch (RuntimeException e) {
                throw AzureCloudException.create("Could not read scale set " + name, e);
            }
            String scaleSetId = uniqueId(scaleSet);
            try {
                onStarting.accept(scaleSetId, before);
            } catch (RuntimeException e) {
                throw AzureCloudException.create("Could not start scaling out scale set " + name, e);
            }
            RuntimeException failure = null;
            try {
                // only the capacity is patched, as az vmss scale does, leaving the rest of the model alone
                Sku current = scaleSet.innerModel().sku();
                long capacity = (current.capacity() == null ? 0 : current.capacity()) + count;
                Sku sku = new Sku().withName(current.name()).withTier(current.tier()).withCapacity(capacity);
                LOGGER.log(Level.INFO, "Scaling out scale set {0} in {1} to {2} instances",
                        new Object[]{name, resourceGroup, capacity});
                azureClient.virtualMachineScaleSets().manager().serviceClient().getVirtualMachineScaleSets()
                        .updateAsync(resourceGroup, name, new VirtualMachineScaleSetUpdate().withSku(sku))
                        .block(timeout);
            } catch (RuntimeException e) {
                failure = e;
            }
            List<ScaleSetInstance> added;
            try {
                added = newInstances(subscriptionId(), scaleSetId, resourceGroup, name, before,
                        scaleSet.virtualMachines().list());
            } catch (RuntimeException e) {
                if (failure != null) {
                    e.addSuppressed(failure);
                }
                throw AzureCloudException.create("Could not list the instances of scale set " + name, e);
            }
            onNewInstances.accept(added);
            if (failure != null) {
                throw AzureCloudException.create(String.format("Scaling out scale set %s by %d failed, %d instances "
                        + "were added", name, count, added.size()), failure);
            }
            LOGGER.log(Level.INFO, "Scale set {0} has new instances {1}", new Object[]{name, added});
            return added;
        } finally {
            lock.unlock();
        }
    }

    /**
     * @return the instances that are not among those before, and not being deleted, such as instances Azure adds
     *     while overprovisioning; in the order of their IDs
     */
    static List<ScaleSetInstance> newInstances(String resourceGroup, String name, Set<String> before,
                                               Iterable<VirtualMachineScaleSetVM> after) {
        return newInstances(null, null, resourceGroup, name, before, after);
    }

    private static List<ScaleSetInstance> newInstances(String subscriptionId, String scaleSetId, String resourceGroup,
                                                       String name, Set<String> before,
                                                       Iterable<VirtualMachineScaleSetVM> after) {
        List<ScaleSetInstance> added = new ArrayList<>();
        for (VirtualMachineScaleSetVM vm : after) {
            if (!before.contains(vmId(vm)) && !isDeleting(vm)) {
                added.add(new ScaleSetInstance(subscriptionId, scaleSetId, resourceGroup, name, vm.instanceId(),
                        recordedVmId(vm)));
            }
        }
        added.sort(Comparator.comparing((ScaleSetInstance instance) -> instance.getInstanceId().length())
                .thenComparing(ScaleSetInstance::getInstanceId));
        return added;
    }

    private static boolean isDeleting(VirtualMachineScaleSetVM vm) {
        VirtualMachineScaleSetVMInner inner = vm.innerModel();
        return inner != null && DELETING.equalsIgnoreCase(inner.provisioningState());
    }

    /**
     * @return the IDs of the instances' VMs, see {@link #vmId}
     */
    private static Set<String> vmIds(Iterable<VirtualMachineScaleSetVM> vms) {
        Set<String> ids = new HashSet<>();
        for (VirtualMachineScaleSetVM vm : vms) {
            ids.add(vmId(vm));
        }
        return ids;
    }

    /**
     * @return the unique ID of the instance's VM, which, unlike its instance ID, is never given to another instance;
     *     its instance ID if Azure gave none
     */
    static String vmId(VirtualMachineScaleSetVM vm) {
        VirtualMachineScaleSetVMInner inner = vm.innerModel();
        String vmId = inner == null ? null : inner.vmId();
        return vmId != null ? vmId : vm.instanceId();
    }

    /**
     * @return the unique ID of the instance's VM, null if Azure gave none
     */
    @CheckForNull
    private static String recordedVmId(VirtualMachineScaleSetVM vm) {
        VirtualMachineScaleSetVMInner inner = vm.innerModel();
        return inner == null ? null : inner.vmId();
    }

    /**
     * @return whether the VM is the instance's, rather than one Azure gave its instance ID to after it was deleted
     */
    static boolean isVmOf(VirtualMachineScaleSetVM vm, ScaleSetInstance instance) {
        String vmId = instance.getVmId();
        return vmId == null || vmId.equals(recordedVmId(vm));
    }

    /**
     * @return the instances of the scale set, none if Azure has no such scale set
     */
    public Set<ScaleSetInstance> instances(String resourceGroup, String name) {
        VirtualMachineScaleSet scaleSet = azureClient.virtualMachineScaleSets().getByResourceGroup(resourceGroup, name);
        if (scaleSet == null) {
            return Set.of();
        }
        String scaleSetId = uniqueId(scaleSet);
        Set<ScaleSetInstance> instances = new HashSet<>();
        for (VirtualMachineScaleSetVM vm : scaleSet.virtualMachines().list()) {
            instances.add(new ScaleSetInstance(subscriptionId(), scaleSetId, resourceGroup, name, vm.instanceId(),
                    recordedVmId(vm)));
        }
        return instances;
    }

    /**
     * Finds the instances a scale out added that was never seen to finish, such as when Jenkins stopped while it
     * ran. Not while the scale set is being scaled out in this Jenkins, so that the instances that adds are not among
     * them.
     *
     * @param scaleSetId the unique ID of the scale set when it was scaled out
     * @param before     the VM IDs of its instances before
     * @return the instances that are not among those before; none if the scale set no longer exists, or is another
     *     one of the same name; null while Azure, or this Jenkins, is still changing the scale set, which may add
     *     more of them
     */
    @CheckForNull
    public List<ScaleSetInstance> instancesAddedSince(String resourceGroup, String name,
                                                      @CheckForNull String scaleSetId, Set<String> before) {
        ReentrantLock lock = scaleOutLock(resourceGroup, name);
        // the clean up, which asks, doesn't wait for a scale out: it asks again next time
        if (!lock.tryLock()) {
            return null;
        }
        try {
            VirtualMachineScaleSet scaleSet;
            try {
                scaleSet = azureClient.virtualMachineScaleSets().getByResourceGroup(resourceGroup, name);
            } catch (ManagementException e) {
                if (isNotFound(e)) {
                    return List.of();
                }
                throw e;
            }
            if (scaleSet == null || !Objects.equals(scaleSetId, uniqueId(scaleSet))) {
                return List.of();
            }
            if (isChanging(scaleSet)) {
                return null;
            }
            return newInstances(subscriptionId(), scaleSetId, resourceGroup, name, before,
                    scaleSet.virtualMachines().list());
        } finally {
            lock.unlock();
        }
    }

    /** @return whether Azure is still creating or updating the scale set, such as for a scale out that timed out */
    static boolean isChanging(VirtualMachineScaleSet scaleSet) {
        String state = scaleSet.innerModel() == null ? null : scaleSet.innerModel().provisioningState();
        return "Updating".equalsIgnoreCase(state) || "Creating".equalsIgnoreCase(state);
    }

    private static ReentrantLock scaleOutLock(String resourceGroup, String name) {
        return SCALE_OUT_LOCKS.computeIfAbsent(UniformScaleSet.key(resourceGroup, name), key -> new ReentrantLock());
    }

    @CheckForNull
    private String subscriptionId() {
        return Util.fixEmpty(azureClient.subscriptionId());
    }

    @CheckForNull
    private static String uniqueId(VirtualMachineScaleSet scaleSet) {
        return scaleSet.innerModel() == null ? null : Util.fixEmpty(scaleSet.innerModel().uniqueId());
    }

    /**
     * @return whether the scale set is the one the instance was added to, and not another one created since under
     *     the same name, whose instance IDs start again
     */
    private static boolean isScaleSetOf(VirtualMachineScaleSet scaleSet, ScaleSetInstance instance) {
        String scaleSetId = instance.getScaleSetId();
        return scaleSetId == null || scaleSetId.equals(uniqueId(scaleSet));
    }

    void setSettlePoll(Duration settlePoll) {
        this.settlePoll = settlePoll;
    }

    /**
     * @return the scale set once Azure isn't changing it: an earlier scale out that timed out can still be adding
     *     instances, which would otherwise be taken for this one's
     */
    private VirtualMachineScaleSet whenSettled(String resourceGroup, String name, Duration timeout)
            throws AzureCloudException {
        long deadline = System.nanoTime() + timeout.toNanos();
        VirtualMachineScaleSet scaleSet = getScaleSet(resourceGroup, name);
        while (isChanging(scaleSet)) {
            if (System.nanoTime() - deadline > 0) {
                throw AzureCloudException.create("Scale set " + name + " is still being changed, such as by an earlier"
                        + " scale out that timed out");
            }
            try {
                Thread.sleep(settlePoll.toMillis());
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw AzureCloudException.create("Interrupted waiting for scale set " + name, e);
            }
            scaleSet = getScaleSet(resourceGroup, name);
        }
        return scaleSet;
    }

    private VirtualMachineScaleSet getScaleSet(String resourceGroup, String name) {
        VirtualMachineScaleSet scaleSet = azureClient.virtualMachineScaleSets().getByResourceGroup(resourceGroup, name);
        if (scaleSet == null) {
            throw new IllegalStateException("Scale set " + name + " was not found in resource group " + resourceGroup);
        }
        return scaleSet;
    }

    /**
     * @return the instance, null if it or its scale set does not exist
     */
    @CheckForNull
    private VirtualMachineScaleSetVM getInstance(ScaleSetInstance instance) {
        try {
            VirtualMachineScaleSet scaleSet = azureClient.virtualMachineScaleSets()
                    .getByResourceGroup(instance.getResourceGroup(), instance.getScaleSetName());
            if (scaleSet == null || !isScaleSetOf(scaleSet, instance)) {
                return null;
            }
            VirtualMachineScaleSetVM vm = scaleSet.virtualMachines().getInstance(instance.getInstanceId());
            return vm == null || !isVmOf(vm, instance) ? null : vm;
        } catch (ManagementException e) {
            if (isNotFound(e)) {
                return null;
            }
            throw e;
        }
    }

    /**
     * Deletes the instance from its scale set, which also lowers the capacity of the scale set by one.
     * An instance that no longer exists is not an error.
     */
    public void deleteInstance(ScaleSetInstance instance) throws AzureCloudException {
        LOGGER.log(Level.INFO, "Deleting scale set instance {0}", instance);
        try {
            if (instance.getVmId() != null) {
                // also checks the scale set
                if (getInstance(instance) == null) {
                    LOGGER.log(Level.INFO, "Scale set instance {0} was already deleted", instance);
                    return;
                }
            } else if (instance.getScaleSetId() != null) {
                VirtualMachineScaleSet scaleSet = azureClient.virtualMachineScaleSets()
                        .getByResourceGroup(instance.getResourceGroup(), instance.getScaleSetName());
                if (scaleSet == null || !isScaleSetOf(scaleSet, instance)) {
                    LOGGER.log(Level.INFO, "Scale set instance {0} was deleted with its scale set", instance);
                    return;
                }
            }
            azureClient.virtualMachineScaleSets().deleteInstances(instance.getResourceGroup(),
                    instance.getScaleSetName(), List.of(instance.getInstanceId()), false);
        } catch (ManagementException e) {
            if (isNotFound(e)) {
                LOGGER.log(Level.INFO, "Scale set instance {0} was already deleted", instance);
                return;
            }
            throw AzureCloudException.create("Could not delete scale set instance " + instance, e);
        } catch (RuntimeException e) {
            throw AzureCloudException.create("Could not delete scale set instance " + instance, e);
        }
    }

    /**
     * @return whether the instance exists; an error from Azure is thrown rather than taken for no
     */
    public boolean exists(ScaleSetInstance instance) {
        return getInstance(instance) != null;
    }

    /**
     * The state of an instance, as far as connecting an agent to it goes.
     */
    public enum InstanceState {
        /** Provisioned and running. */
        RUNNING,
        /** Still being created, updated or started. */
        CHANGING,
        /** Gone, failed, or stopped. */
        NOT_RUNNING
    }

    /**
     * @return the state of the instance
     */
    public InstanceState state(ScaleSetInstance instance) {
        VirtualMachineScaleSetVM vm = getInstance(instance);
        if (vm == null) {
            return InstanceState.NOT_RUNNING;
        }
        VirtualMachineScaleSetVMInner inner = vm.innerModel();
        String provisioning = inner == null ? null : inner.provisioningState();
        if ("Creating".equalsIgnoreCase(provisioning) || "Updating".equalsIgnoreCase(provisioning)) {
            return InstanceState.CHANGING;
        }
        if (provisioning != null && !"Succeeded".equalsIgnoreCase(provisioning)) {
            return InstanceState.NOT_RUNNING;
        }
        PowerState power = vm.powerState();
        if (PowerState.RUNNING.equals(power)) {
            return InstanceState.RUNNING;
        }
        // no power state yet, before the instance view has one
        return power == null || PowerState.STARTING.equals(power)
                ? InstanceState.CHANGING : InstanceState.NOT_RUNNING;
    }

    /**
     * The details of an instance that an agent needs.
     *
     * @param privateIp the private IP address of the instance's primary network interface
     * @param osType    the operating system of the instance
     */
    public record InstanceDetails(String privateIp, OperatingSystemTypes osType) {
    }

    /**
     * @return the private IP address and operating system of the instance
     * @throws AzureCloudException if the instance does not exist or has no private IP address
     */
    public InstanceDetails details(ScaleSetInstance instance) throws AzureCloudException {
        VirtualMachineScaleSetVM vm;
        try {
            vm = getInstance(instance);
        } catch (RuntimeException e) {
            throw AzureCloudException.create("Could not read scale set instance " + instance, e);
        }
        if (vm == null) {
            throw AzureCloudException.create("Scale set instance " + instance + " does not exist");
        }
        String privateIp = null;
        for (VirtualMachineScaleSetNetworkInterface nic : vm.listNetworkInterfaces()) {
            boolean primary = nic.innerModel() != null && Boolean.TRUE.equals(nic.innerModel().primary());
            if (privateIp == null || primary) {
                privateIp = nic.primaryPrivateIP();
            }
        }
        if (privateIp == null) {
            throw AzureCloudException.create("Scale set instance " + instance + " has no private IP address");
        }
        return new InstanceDetails(privateIp, osType(vm));
    }

    private static OperatingSystemTypes osType(VirtualMachineScaleSetVM vm) {
        OperatingSystemTypes osType = null;
        try {
            osType = vm.osType();
        } catch (RuntimeException e) {
            LOGGER.log(Level.FINE, "The OS disk of " + vm.instanceId() + " has no OS type", e);
        }
        if (osType == null && vm.osProfile() != null) {
            osType = vm.osProfile().windowsConfiguration() != null
                    ? OperatingSystemTypes.WINDOWS : OperatingSystemTypes.LINUX;
        }
        return osType == null ? OperatingSystemTypes.LINUX : osType;
    }

    /**
     * Runs a script on the instance with Run Command, and waits for it to finish.
     *
     * @param timeout how long to wait for the script, which could otherwise hold provisioning up for as long as Run
     *     Command lets it run
     * @return the output of the script
     */
    public String runScript(ScaleSetInstance instance, OperatingSystemTypes osType, List<String> script,
                            Duration timeout) throws AzureCloudException {
        RunCommandInput input = new RunCommandInput()
                .withCommandId(osType == OperatingSystemTypes.WINDOWS ? "RunPowerShellScript" : "RunShellScript")
                .withScript(script);
        try {
            RunCommandResult result = azureClient.virtualMachineScaleSets().runCommandVMInstanceAsync(
                    instance.getResourceGroup(), instance.getScaleSetName(), instance.getInstanceId(), input)
                    .block(timeout);
            StringBuilder output = new StringBuilder();
            if (result != null && result.value() != null) {
                for (InstanceViewStatus status : result.value()) {
                    output.append(status.code()).append(": ").append(status.message()).append('\n');
                }
            }
            return output.toString();
        } catch (RuntimeException e) {
            throw AzureCloudException.create("Could not run the init script on scale set instance " + instance, e);
        }
    }

    /** Printed by the start script, followed by the init script's exit code. */
    static final String EXIT_MARKER = "jenkins-init-script-exit=";

    private static final Pattern USING = Pattern.compile("(?i)^using\\s+(namespace|module|assembly)\\s");

    private static final Pattern EXIT_CODE = Pattern.compile(Pattern.quote(EXIT_MARKER) + "(-?\\d+)");

    /** How much of the output of a failed init script goes in the error. */
    private static final int OUTPUT_LINES = 20;

    /**
     * The script that Run Command runs to start an inbound agent: it writes the template's init script to a file
     * and runs it with the Jenkins URL, the agent's name and its secret as arguments, as the custom script extension
     * does for the agents of other templates.
     *
     * <p>The init script is passed encoded, so that its content needs no quoting. The arguments are put in the file
     * with it, which only administrators can read and which is deleted once the script has run, rather than on a
     * command line, which other users can see. On Windows the script is run as a script block, which keeps
     * {@code $args}, {@code param()}, {@code exit} and {@code $PSScriptRoot} working as in a script of its own.
     */
    public static List<String> inboundStartScript(OperatingSystemTypes osType, String initScript, String jenkinsUrl,
                                                  String agentName, String secret) {
        String text = initScript == null ? "" : initScript;
        // the BOM makes Windows PowerShell read the script as UTF-8, as for the agents of other templates
        String encoded = Base64.getEncoder().encodeToString((osType == OperatingSystemTypes.WINDOWS
                ? "\uFEFF" + inScriptBlock(text) + " " + powerShellQuote(jenkinsUrl) + " "
                        + powerShellQuote(agentName) + " " + powerShellQuote(secret) + "\n"
                : "set -- " + shellQuote(jenkinsUrl) + " " + shellQuote(agentName) + " " + shellQuote(secret) + "\n"
                        + text).getBytes(StandardCharsets.UTF_8));
        if (osType == OperatingSystemTypes.WINDOWS) {
            return List.of(
                    "$ErrorActionPreference = 'Stop'",
                    // in a new folder that can't be guessed, so that no other user can have created the file first
                    "$dir = Join-Path $env:TEMP ('jenkins-agent-init-' + [guid]::NewGuid())",
                    "New-Item -ItemType Directory -Path $dir | Out-Null",
                    // readable only by SYSTEM and administrators, whatever the image allows in the temporary directory
                    "if ($IsWindows -ne $false) {",
                    "  $acl = New-Object System.Security.AccessControl.DirectorySecurity",
                    "  $acl.SetAccessRuleProtection($true, $false)",
                    "  foreach ($sid in 'S-1-5-18', 'S-1-5-32-544') {",
                    "    $acl.AddAccessRule((New-Object System.Security.AccessControl.FileSystemAccessRule("
                            + "(New-Object System.Security.Principal.SecurityIdentifier $sid), 'FullControl', "
                            + "'ContainerInherit, ObjectInherit', 'None', 'Allow')))",
                    "  }",
                    "  Set-Acl -Path $dir -AclObject $acl",
                    "}",
                    "$script = Join-Path $dir 'jenkins-agent-init.ps1'",
                    "[System.IO.File]::WriteAllBytes($script, [System.Convert]::FromBase64String('" + encoded + "'))",
                    "& powershell.exe -ExecutionPolicy Unrestricted -File $script",
                    "$rc = $LASTEXITCODE",
                    "Remove-Item -Recurse -Force $dir",
                    "Write-Output ('" + EXIT_MARKER + "' + $rc)");
        }
        return List.of(
                "set -e",
                "script=$(mktemp /tmp/jenkins-agent-init.XXXXXX)",
                "echo '" + encoded + "' | base64 -d > \"$script\"",
                "rc=0",
                "bash \"$script\" || rc=$?",
                "rm -f \"$script\"",
                "echo " + EXIT_MARKER + "$rc");
    }

    /**
     * Checks that the init script run by {@link #inboundStartScript} succeeded. Run Command reports success whatever
     * the script's exit code, so the start script prints it last, where it is always in the output Run Command
     * returns.
     *
     * @param output what Run Command returned
     * @param secret the agent's secret, hidden in the error in case the script printed it
     * @throws AzureCloudException if the script failed, or didn't report its exit code
     */
    public static void checkInitScript(String output, String secret) throws AzureCloudException {
        String text = output == null ? "" : output;
        String exitCode = null;
        // only from the standard output, which the start script prints it to, and not from what the script printed
        // to its standard error
        boolean stdout = false;
        for (String line : text.lines().toList()) {
            if (line.startsWith("[stdout]") || line.startsWith("ComponentStatus/StdOut/")) {
                stdout = true;
            } else if (line.startsWith("[stderr]") || line.startsWith("ComponentStatus/")
                    || line.startsWith("ProvisioningState/")) {
                stdout = false;
            }
            Matcher matcher = EXIT_CODE.matcher(line);
            if (stdout && matcher.find()) {
                exitCode = matcher.group(1);
            }
        }
        if ("0".equals(exitCode)) {
            return;
        }
        String visible = secret == null || secret.isEmpty() ? text : text.replace(secret, "****");
        List<String> lines = visible.lines().toList();
        String tail = String.join("\n", lines.subList(Math.max(0, lines.size() - OUTPUT_LINES), lines.size()));
        throw AzureCloudException.create((exitCode == null
                ? "The init script did not finish"
                : "The init script failed with exit code " + exitCode) + ". Its output ended with:\n" + tail);
    }

    private static String shellQuote(String value) {
        return "'" + value.replace("'", "'\\''") + "'";
    }

    /**
     * Wraps a PowerShell script in a script block, leaving the {@code using} statements it starts with before it, where
     * PowerShell requires them.
     */
    static String inScriptBlock(String script) {
        StringBuilder usings = new StringBuilder();
        StringBuilder body = new StringBuilder();
        boolean leading = true;
        for (String line : script.split("\n", -1)) {
            String trimmed = line.trim();
            if (leading && USING.matcher(trimmed).find()) {
                usings.append(line).append('\n');
            } else {
                if (!trimmed.isEmpty() && !trimmed.startsWith("#")) {
                    leading = false;
                }
                body.append(line).append('\n');
            }
        }
        return usings + "& {\n" + body + "}";
    }

    private static String powerShellQuote(String value) {
        return "'" + value.replace("'", "''") + "'";
    }

    /**
     * Checks that the scale set exists, can be read with the plugin's credentials and is in Uniform orchestration
     * mode without overprovisioning.
     *
     * @return the problems, empty if there are none
     */
    public List<String> verify(String resourceGroup, String name) {
        List<String> errors = new ArrayList<>();
        if (name == null) {
            errors.add(Messages.UniformScaleSet_Name_Required());
            return errors;
        }
        VirtualMachineScaleSet scaleSet;
        try {
            scaleSet = azureClient.virtualMachineScaleSets().getByResourceGroup(resourceGroup, name);
        } catch (ManagementException e) {
            int status = e.getResponse() == null ? 0 : e.getResponse().getStatusCode();
            if (status == HttpURLConnection.HTTP_FORBIDDEN) {
                errors.add(Messages.UniformScaleSet_Forbidden(name, resourceGroup));
            } else if (isNotFound(e)) {
                errors.add(Messages.UniformScaleSet_Not_Found(name, resourceGroup));
            } else {
                errors.add(Messages.UniformScaleSet_Not_Read(name, resourceGroup, e.getMessage()));
            }
            return errors;
        } catch (RuntimeException e) {
            errors.add(Messages.UniformScaleSet_Not_Read(name, resourceGroup, e.getMessage()));
            return errors;
        }
        if (scaleSet == null) {
            errors.add(Messages.UniformScaleSet_Not_Found(name, resourceGroup));
            return errors;
        }
        if (scaleSet.orchestrationMode() != OrchestrationMode.UNIFORM) {
            errors.add(Messages.UniformScaleSet_Not_Uniform(name, scaleSet.orchestrationMode()));
        }
        if (scaleSet.overProvisionEnabled()) {
            errors.add(Messages.UniformScaleSet_Overprovisioning(name));
        }
        return errors;
    }

    private static boolean isNotFound(ManagementException e) {
        return e.getResponse() != null && e.getResponse().getStatusCode() == HttpURLConnection.HTTP_NOT_FOUND;
    }
}
