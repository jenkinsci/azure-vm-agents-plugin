package com.microsoft.azure.vmagent.scaleset;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.contains;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.empty;
import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.is;
import static org.hamcrest.Matchers.not;
import static org.hamcrest.Matchers.nullValue;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.RETURNS_DEEP_STUBS;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.azure.core.http.HttpResponse;
import com.azure.core.http.rest.PagedFlux;
import com.azure.core.http.rest.PagedIterable;
import com.azure.core.http.rest.PagedResponseBase;
import com.azure.core.management.exception.ManagementException;
import com.azure.resourcemanager.AzureResourceManager;
import com.azure.resourcemanager.compute.ComputeManager;
import com.azure.resourcemanager.compute.fluent.ComputeManagementClient;
import com.azure.resourcemanager.compute.fluent.VirtualMachineScaleSetsClient;
import com.azure.resourcemanager.compute.fluent.models.VirtualMachineScaleSetInner;
import com.azure.resourcemanager.compute.fluent.models.VirtualMachineScaleSetVMInner;
import com.azure.resourcemanager.compute.models.OperatingSystemTypes;
import com.azure.resourcemanager.compute.models.OrchestrationMode;
import com.azure.resourcemanager.compute.models.PowerState;
import com.azure.resourcemanager.compute.models.Sku;
import com.azure.resourcemanager.compute.models.VirtualMachineScaleSet;
import com.azure.resourcemanager.compute.models.VirtualMachineScaleSetUpdate;
import com.azure.resourcemanager.compute.models.VirtualMachineScaleSetVM;
import com.azure.resourcemanager.compute.models.VirtualMachineScaleSets;
import com.microsoft.azure.vmagent.Messages;
import com.microsoft.azure.vmagent.exceptions.AzureCloudException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import reactor.core.publisher.Mono;

/**
 * The Azure calls for scale set agents, against a mocked Azure.
 */
class ScaleSetServiceTest {

    private static final Duration TIMEOUT = Duration.ofSeconds(5);

    private AzureResourceManager azure;
    private VirtualMachineScaleSet scaleSet;
    private VirtualMachineScaleSetsClient scaleSets;

    @BeforeEach
    void setUp() {
        azure = mock(AzureResourceManager.class, RETURNS_DEEP_STUBS);
        scaleSet = mock(VirtualMachineScaleSet.class, RETURNS_DEEP_STUBS);
        when(azure.virtualMachineScaleSets().getByResourceGroup("vmss-rg", "agents")).thenReturn(scaleSet);
        scaleSets = mock(VirtualMachineScaleSetsClient.class);
        ComputeManager manager = mock(ComputeManager.class);
        ComputeManagementClient client = mock(ComputeManagementClient.class);
        when(azure.virtualMachineScaleSets().manager()).thenReturn(manager);
        when(manager.serviceClient()).thenReturn(client);
        when(client.getVirtualMachineScaleSets()).thenReturn(scaleSets);
        when(scaleSet.innerModel().sku()).thenReturn(
                new Sku().withName("Standard_D2s_v5").withTier("Standard").withCapacity(2L));
    }

    static VirtualMachineScaleSetVM vm(String instanceId) {
        return vm(instanceId, "Succeeded");
    }

    static VirtualMachineScaleSetVM vm(String instanceId, String provisioningState) {
        VirtualMachineScaleSetVM vm = mock(VirtualMachineScaleSetVM.class);
        when(vm.instanceId()).thenReturn(instanceId);
        VirtualMachineScaleSetVMInner inner = mock(VirtualMachineScaleSetVMInner.class);
        when(inner.provisioningState()).thenReturn(provisioningState);
        when(vm.innerModel()).thenReturn(inner);
        return vm;
    }

    static <T> PagedIterable<T> instances(List<T> items) {
        return new PagedIterable<>(new PagedFlux<>(() -> Mono.just(
                new PagedResponseBase<Void, T>(null, 200, null, items, null, null))));
    }

    @SafeVarargs
    static <T> PagedIterable<T> instances(T... items) {
        return instances(Arrays.asList(items));
    }

    private static ScaleSetInstance instance(String id) {
        return new ScaleSetInstance("vmss-rg", "agents", id);
    }

    private static ManagementException error(int status) {
        HttpResponse response = mock(HttpResponse.class);
        when(response.getStatusCode()).thenReturn(status);
        return new ManagementException("status " + status, response);
    }

    @Test
    void scaleOutIncreasesTheCapacityAndFindsTheNewInstances() throws Exception {
        PagedIterable<VirtualMachineScaleSetVM> before = instances(vm("0"), vm("1"));
        PagedIterable<VirtualMachineScaleSetVM> after = instances(vm("0"), vm("1"), vm("10"), vm("2"));
        when(scaleSet.virtualMachines().list()).thenReturn(before, after);
        when(scaleSets.updateAsync(eq("vmss-rg"), eq("agents"), any()))
                .thenReturn(Mono.just(new VirtualMachineScaleSetInner()));
        List<ScaleSetInstance> recorded = new ArrayList<>();

        List<ScaleSetInstance> added = new ScaleSetService(azure)
                .scaleOut("vmss-rg", "agents", 2, TIMEOUT, recorded::addAll);

        // in the order of their IDs, which are numbers
        assertThat(added, contains(instance("2"), instance("10")));
        assertThat(recorded, is(added));
        ArgumentCaptor<VirtualMachineScaleSetUpdate> update = ArgumentCaptor.forClass(VirtualMachineScaleSetUpdate.class);
        verify(scaleSets).updateAsync(eq("vmss-rg"), eq("agents"), update.capture());
        // only the capacity is changed
        assertThat(update.getValue().sku().capacity(), is(4L));
        assertThat(update.getValue().sku().name(), is("Standard_D2s_v5"));
        assertThat(update.getValue().virtualMachineProfile() == null, is(true));
    }

    @Test
    void instancesBeingDeletedAreNotNew() {
        List<ScaleSetInstance> added = ScaleSetService.newInstances("vmss-rg", "agents", Set.of("0"),
                List.of(vm("0"), vm("3"), vm("4", "Deleting"), vm("5", "Creating")));

        assertThat(added, contains(instance("3"), instance("5")));
    }

    @Test
    void anInstanceGivenTheIdOfOneDeletedMeanwhileIsNew() {
        VirtualMachineScaleSetVM deleted = vm("1");
        when(deleted.innerModel().vmId()).thenReturn("vm-a");
        VirtualMachineScaleSetVM replacement = vm("1");
        when(replacement.innerModel().vmId()).thenReturn("vm-b");
        Set<String> before = Set.of(ScaleSetService.vmId(deleted));

        assertThat(ScaleSetService.newInstances("vmss-rg", "agents", before, List.of(replacement)),
                contains(new ScaleSetInstance(null, null, "vmss-rg", "agents", "1", "vm-b")));
        assertThat(ScaleSetService.newInstances("vmss-rg", "agents", before, List.of(deleted)), empty());
    }

    @Test
    void aVmGivenTheInstanceIdOfADeletedOneIsNotTakenForIt() throws Exception {
        ScaleSetInstance deleted = new ScaleSetInstance(null, null, "vmss-rg", "agents", "1", "vm-a");
        VirtualMachineScaleSetVM replacement = vm("1");
        when(replacement.innerModel().vmId()).thenReturn("vm-b");
        when(scaleSet.virtualMachines().getInstance("1")).thenReturn(replacement);
        when(scaleSet.virtualMachines().list()).thenReturn(instances(replacement));
        ScaleSetService service = new ScaleSetService(azure);

        assertThat(service.exists(deleted), is(false));
        assertThat(service.state(deleted), is(ScaleSetService.InstanceState.NOT_RUNNING));
        assertThrows(AzureCloudException.class, () -> service.details(deleted));
        // the clean up of the deleted instance finds it gone, and leaves the replacement alone
        assertThat(service.instances("vmss-rg", "agents").stream().map(ScaleSetInstance::getVmId).toList(),
                contains("vm-b"));
        service.deleteInstance(deleted);
        verify(azure.virtualMachineScaleSets(), never()).deleteInstances(anyString(), anyString(), any(),
                anyBoolean());

        ScaleSetInstance current = new ScaleSetInstance(null, null, "vmss-rg", "agents", "1", "vm-b");
        // whose agent has a name, and so an inbound secret, of its own
        assertThat(new ScaleSetInstance(null, null, "vmss-rg", "agents", "1",
                "3f2a9c1b-4d5e-6f70-8192-a3b4c5d6e7f8").getAgentName(), is("agents_1-3f2a9c1b"));
        assertThat(current.getAgentName(), is("agents_1-vm-b"));
        assertThat(deleted.getAgentName(), is("agents_1-vm-a"));
        assertThat(service.exists(current), is(true));
        service.deleteInstance(current);
        verify(azure.virtualMachineScaleSets()).deleteInstances("vmss-rg", "agents", List.of("1"), false);
    }

    @Test
    void instancesAddedByAFailedScaleOutAreStillRecorded() {
        PagedIterable<VirtualMachineScaleSetVM> first = instances(vm("0"));
        PagedIterable<VirtualMachineScaleSetVM> second = instances(vm("0"), vm("1"));
        when(scaleSet.virtualMachines().list()).thenReturn(first, second);
        when(scaleSets.updateAsync(anyString(), anyString(), any()))
                .thenReturn(Mono.error(new IllegalStateException("extension failed")));
        List<ScaleSetInstance> recorded = new ArrayList<>();

        AzureCloudException e = assertThrows(AzureCloudException.class, () -> new ScaleSetService(azure)
                .scaleOut("vmss-rg", "agents", 2, TIMEOUT, recorded::addAll));

        assertThat(recorded, contains(instance("1")));
        assertThat(e.getMessage(), containsString("1 instances were added"));
    }

    @Test
    void scaleOutsOfTheSameScaleSetDoNotClaimTheSameInstances() throws Exception {
        // Azure, where each scale out adds an instance with the next ID once it completes
        List<VirtualMachineScaleSetVM> vms = new ArrayList<>(List.of(vm("0")));
        List<VirtualMachineScaleSetVM> pending = new ArrayList<>(List.of(vm("1"), vm("2"), vm("3"), vm("4")));
        when(scaleSet.virtualMachines().list()).thenAnswer(invocation -> {
            synchronized (vms) {
                return instances(new ArrayList<>(vms));
            }
        });
        when(scaleSets.updateAsync(anyString(), anyString(), any())).thenAnswer(invocation -> Mono.fromCallable(() -> {
            Thread.sleep(50);
            synchronized (vms) {
                vms.add(pending.remove(0));
            }
            return new VirtualMachineScaleSetInner();
        }));
        ScaleSetService service = new ScaleSetService(azure);
        List<List<ScaleSetInstance>> results = new ArrayList<>();
        List<Thread> threads = new ArrayList<>();
        for (int i = 0; i < 4; i++) {
            Thread thread = new Thread(() -> {
                try {
                    List<ScaleSetInstance> added = service.scaleOut("vmss-rg", "agents", 1, TIMEOUT, x -> { });
                    synchronized (results) {
                        results.add(added);
                    }
                } catch (AzureCloudException e) {
                    throw new AssertionError(e);
                }
            });
            threads.add(thread);
            thread.start();
        }
        for (Thread thread : threads) {
            thread.join();
        }

        List<ScaleSetInstance> all = results.stream().flatMap(List::stream).toList();
        assertThat(all.size(), is(4));
        assertThat(Set.copyOf(all).size(), is(4));
    }

    @Test
    void deletingAnInstanceDeletesOnlyThatInstance() throws Exception {
        new ScaleSetService(azure).deleteInstance(instance("7"));

        verify(azure.virtualMachineScaleSets()).deleteInstances("vmss-rg", "agents", List.of("7"), false);
        verify(azure.virtualMachineScaleSets(), never()).deleteByResourceGroup(anyString(), anyString());
        verify(azure.virtualMachineScaleSets(), never())
                .deleteByResourceGroup(anyString(), anyString(), anyBoolean());
    }

    @Test
    void anInstanceThatIsAlreadyDeletedIsNotAnError() throws Exception {
        ManagementException notFound = error(404);
        VirtualMachineScaleSets collection = azure.virtualMachineScaleSets();
        doThrow(notFound).when(collection)
                .deleteInstances(anyString(), anyString(), any(), anyBoolean());

        new ScaleSetService(azure).deleteInstance(instance("7"));
    }

    @Test
    void otherErrorsDeletingAnInstanceAreThrown() {
        ManagementException serverError = error(500);
        VirtualMachineScaleSets collection = azure.virtualMachineScaleSets();
        doThrow(serverError).when(collection)
                .deleteInstances(anyString(), anyString(), any(), anyBoolean());

        assertThrows(AzureCloudException.class, () -> new ScaleSetService(azure).deleteInstance(instance("7")));
    }

    @Test
    void anInstanceThatIsNotFoundDoesNotExist() {
        ManagementException notFound = error(404);
        ManagementException serverError = error(500);
        VirtualMachineScaleSetVM eight = vm("8");
        when(scaleSet.virtualMachines().getInstance("7")).thenThrow(notFound);
        when(scaleSet.virtualMachines().getInstance("8")).thenReturn(eight);
        when(scaleSet.virtualMachines().getInstance("9")).thenThrow(serverError);

        ScaleSetService service = new ScaleSetService(azure);
        assertThat(service.exists(instance("7")), is(false));
        assertThat(service.exists(instance("8")), is(true));
        // an error is not taken for an instance that doesn't exist
        assertThrows(ManagementException.class, () -> service.exists(instance("9")));
    }

    @Test
    void anInstanceThatIsStillBeingCreatedOrStartedIsChanging() {
        VirtualMachineScaleSetVM updating = vm("1", "Updating");
        VirtualMachineScaleSetVM starting = vm("2");
        when(starting.powerState()).thenReturn(PowerState.STARTING);
        VirtualMachineScaleSetVM running = vm("3");
        when(running.powerState()).thenReturn(PowerState.RUNNING);
        VirtualMachineScaleSetVM stopped = vm("4");
        when(stopped.powerState()).thenReturn(PowerState.STOPPED);
        VirtualMachineScaleSetVM failed = vm("5", "Failed");
        ManagementException notFound = error(404);
        when(scaleSet.virtualMachines().getInstance("1")).thenReturn(updating);
        when(scaleSet.virtualMachines().getInstance("2")).thenReturn(starting);
        when(scaleSet.virtualMachines().getInstance("3")).thenReturn(running);
        when(scaleSet.virtualMachines().getInstance("4")).thenReturn(stopped);
        when(scaleSet.virtualMachines().getInstance("5")).thenReturn(failed);
        when(scaleSet.virtualMachines().getInstance("6")).thenThrow(notFound);

        ScaleSetService service = new ScaleSetService(azure);
        assertThat(service.state(instance("1")), is(ScaleSetService.InstanceState.CHANGING));
        assertThat(service.state(instance("2")), is(ScaleSetService.InstanceState.CHANGING));
        assertThat(service.state(instance("3")), is(ScaleSetService.InstanceState.RUNNING));
        assertThat(service.state(instance("4")), is(ScaleSetService.InstanceState.NOT_RUNNING));
        assertThat(service.state(instance("5")), is(ScaleSetService.InstanceState.NOT_RUNNING));
        assertThat(service.state(instance("6")), is(ScaleSetService.InstanceState.NOT_RUNNING));
    }

    @Test
    void verificationAcceptsAUniformScaleSetWithoutOverprovisioning() {
        when(scaleSet.orchestrationMode()).thenReturn(OrchestrationMode.UNIFORM);
        when(scaleSet.overProvisionEnabled()).thenReturn(false);

        assertThat(new ScaleSetService(azure).verify("vmss-rg", "agents"), empty());
    }

    @Test
    void verificationRejectsAFlexibleScaleSet() {
        when(scaleSet.orchestrationMode()).thenReturn(OrchestrationMode.FLEXIBLE);

        assertThat(new ScaleSetService(azure).verify("vmss-rg", "agents"),
                contains(Messages.UniformScaleSet_Not_Uniform("agents", OrchestrationMode.FLEXIBLE)));
    }

    @Test
    void verificationRejectsOverprovisioning() {
        when(scaleSet.orchestrationMode()).thenReturn(OrchestrationMode.UNIFORM);
        when(scaleSet.overProvisionEnabled()).thenReturn(true);

        assertThat(new ScaleSetService(azure).verify("vmss-rg", "agents"),
                contains(Messages.UniformScaleSet_Overprovisioning("agents")));
    }

    @Test
    void verificationReportsAMissingScaleSet() {
        ManagementException notFound = error(404);
        when(azure.virtualMachineScaleSets().getByResourceGroup("vmss-rg", "missing")).thenThrow(notFound);

        assertThat(new ScaleSetService(azure).verify("vmss-rg", "missing"),
                contains(Messages.UniformScaleSet_Not_Found("missing", "vmss-rg")));
    }

    @Test
    void verificationReportsCredentialsThatCannotReadTheScaleSet() {
        ManagementException forbidden = error(403);
        when(azure.virtualMachineScaleSets().getByResourceGroup("vmss-rg", "secret")).thenThrow(forbidden);

        assertThat(new ScaleSetService(azure).verify("vmss-rg", "secret"),
                contains(Messages.UniformScaleSet_Forbidden("secret", "vmss-rg")));
    }

    private static String decodedScript(List<String> lines) {
        Matcher matcher = Pattern.compile("(?:FromBase64String\\(|echo )'([A-Za-z0-9+/=]+)'")
                .matcher(String.join("\n", lines));
        assertThat(matcher.find(), is(true));
        return new String(Base64.getDecoder().decode(matcher.group(1)), StandardCharsets.UTF_8);
    }

    @Test
    void inboundStartScriptRunsTheInitScriptWithTheAgentArgumentsOnLinux() {
        String init = "#!/bin/bash\necho \"it's $1\" > /tmp/out\n";

        List<String> script = ScaleSetService.inboundStartScript(OperatingSystemTypes.LINUX, init,
                "https://jenkins.example.com/", "agents_3", "abc123");

        // the arguments are in the script, which only root can read, and not on its command line
        assertThat(decodedScript(script), is("set -- 'https://jenkins.example.com/' 'agents_3' 'abc123'\n" + init));
        assertThat(String.join("\n", script).contains("abc123"), is(false));
        assertThat(script.get(script.size() - 3), is("bash \"$script\" || rc=$?"));
        assertThat(script.get(script.size() - 1), is("echo jenkins-init-script-exit=$rc"));
    }

    @Test
    void theLinuxStartScriptGivesTheInitScriptItsArguments() throws Exception {
        org.junit.jupiter.api.Assumptions.assumeTrue(new java.io.File("/bin/bash").canExecute(), "needs bash");
        java.nio.file.Path out = java.nio.file.Files.createTempFile("init-script", ".out");
        try {
            String init = "#!/bin/bash\nprintf '%s|' \"$1\" \"$2\" \"$3\" > " + out + "\nexit 3\n";
            List<String> script = ScaleSetService.inboundStartScript(OperatingSystemTypes.LINUX, init,
                    "https://jenkins.example.com/", "it's agents_3", "a$b c");
            Process bash = new ProcessBuilder("/bin/bash", "-c", String.join("\n", script))
                    .redirectErrorStream(true).start();
            String output = new String(bash.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
            bash.waitFor();

            assertThat(java.nio.file.Files.readString(out), is("https://jenkins.example.com/|it's agents_3|a$b c|"));
            assertThat(output, containsString("jenkins-init-script-exit=3"));
        } finally {
            java.nio.file.Files.delete(out);
        }
    }

    @Test
    void inboundStartScriptRunsTheInitScriptWithTheAgentArgumentsOnWindows() {
        String init = "$jenkinsserverurl = $args[0]\nWrite-Output 'started'\n";

        List<String> script = ScaleSetService.inboundStartScript(OperatingSystemTypes.WINDOWS, init,
                "https://jenkins.example.com/", "it's", "abc123");

        // with a BOM, for Windows PowerShell to read it as UTF-8, and the arguments in the file
        assertThat(decodedScript(script),
                is("\uFEFF& {\n" + init + "\n} 'https://jenkins.example.com/' 'it''s' 'abc123'\n"));
        assertThat(script, hasItem("$dir = Join-Path $env:TEMP ('jenkins-agent-init-' + [guid]::NewGuid())"));
        assertThat(script, hasItem("  Set-Acl -Path $dir -AclObject $acl"));
        assertThat(String.join("\n", script), not(containsString("abc123")));
        assertThat(script, hasItem("& powershell.exe -ExecutionPolicy Unrestricted -File $script"));
        assertThat(script.get(script.size() - 1), is("Write-Output ('jenkins-init-script-exit=' + $rc)"));
    }

    @Test
    void theWindowsStartScriptGivesTheInitScriptItsArguments() throws Exception {
        java.io.File pwsh = java.util.stream.Stream.of("/snap/bin/pwsh", "/usr/bin/pwsh", "/usr/local/bin/pwsh")
                .map(java.io.File::new).filter(java.io.File::canExecute).findFirst().orElse(null);
        org.junit.jupiter.api.Assumptions.assumeTrue(pwsh != null, "needs PowerShell");
        java.nio.file.Path dir = java.nio.file.Files.createTempDirectory("init-script");
        try {
            java.nio.file.Path out = dir.resolve("args.out");
            String init = "# a comment\nusing namespace System.Text\nparam($url, $name)\n"
                    + "$text = [StringBuilder]::new($url + '|' + $name + '|' + $args[0] + '|')\n"
                    + "Set-Content -NoNewline -Path '" + out + "' -Value ($text.ToString()"
                    + " + (Split-Path -Leaf $PSScriptRoot).StartsWith('jenkins-agent-init-'))\nexit 3\n";
            List<String> script = ScaleSetService.inboundStartScript(OperatingSystemTypes.WINDOWS, init,
                    "https://jenkins.example.com/", "it's agents_3", "a$b c");
            String start = String.join("\n", script).replace("& powershell.exe", "& '" + pwsh + "'");
            ProcessBuilder builder = new ProcessBuilder(pwsh.getPath(), "-NoProfile", "-Command", start)
                    .redirectErrorStream(true);
            builder.environment().put("TEMP", dir.toString());
            Process process = builder.start();
            String output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
            process.waitFor();

            assertThat(output, java.nio.file.Files.readString(out),
                    is("https://jenkins.example.com/|it's agents_3|a$b c|True"));
            assertThat(output, containsString("jenkins-init-script-exit=3"));
            // the folder with the secret is gone
            try (var left = java.nio.file.Files.list(dir)) {
                assertThat(left.map(p -> p.getFileName().toString()).toList(), contains("args.out"));
            }
        } finally {
            try (var files = java.nio.file.Files.walk(dir)) {
                files.sorted(java.util.Comparator.reverseOrder()).map(java.nio.file.Path::toFile)
                        .forEach(java.io.File::delete);
            }
        }
    }

    @Test
    void anInitScriptThatExitedWithZeroSucceeded() throws AzureCloudException {
        ScaleSetService.checkInitScript("ProvisioningState/succeeded: Enable succeeded: \n[stdout]\nstarted\n"
                + "jenkins-init-script-exit=0\n\n[stderr]\n", "abc123");
    }

    @Test
    void anInitScriptThatFailedIsReportedWithItsOutputAndWithoutTheSecret() {
        AzureCloudException e = assertThrows(AzureCloudException.class, () -> ScaleSetService.checkInitScript(
                "ProvisioningState/succeeded: Enable succeeded: \n[stdout]\n+ echo abc123\nabc123\n"
                        + "jenkins-init-script-exit=22\n\n[stderr]\ncurl: (22) The requested URL returned error: 404\n",
                "abc123"));

        assertThat(e.getMessage(), containsString("failed with exit code 22"));
        assertThat(e.getMessage(), containsString("curl: (22) The requested URL returned error: 404"));
        assertThat(e.getMessage(), containsString("+ echo ****"));
        assertThat(e.getMessage().contains("abc123"), is(false));
    }

    @Test
    void theExitCodeIsOnlyReadFromTheStandardOutput() throws AzureCloudException {
        AzureCloudException e = assertThrows(AzureCloudException.class, () -> ScaleSetService.checkInitScript(
                "ProvisioningState/succeeded: Enable succeeded: \n[stdout]\njenkins-init-script-exit=1\n\n[stderr]\n"
                        + "jenkins-init-script-exit=0\n", "abc123"));
        assertThat(e.getMessage(), containsString("failed with exit code 1"));

        // as Run Command returns it for Windows
        e = assertThrows(AzureCloudException.class, () -> ScaleSetService.checkInitScript(
                "ComponentStatus/StdOut/succeeded: started\njenkins-init-script-exit=1\n"
                        + "ComponentStatus/StdErr/succeeded: jenkins-init-script-exit=0\n", "abc123"));
        assertThat(e.getMessage(), containsString("failed with exit code 1"));
        ScaleSetService.checkInitScript("ComponentStatus/StdOut/succeeded: jenkins-init-script-exit=0\n"
                + "ComponentStatus/StdErr/succeeded: \n", "abc123");
    }

    @Test
    void anInitScriptThatDidNotReportItsExitCodeFailed() {
        AzureCloudException e = assertThrows(AzureCloudException.class,
                () -> ScaleSetService.checkInitScript("ProvisioningState/succeeded: Enable succeeded: \n", "abc123"));

        assertThat(e.getMessage(), containsString("did not finish"));
    }

    @Test
    void aScriptThatDoesNotFinishIsGivenUpOnAtTheTimeout() {
        when(azure.virtualMachineScaleSets().runCommandVMInstanceAsync(anyString(), anyString(), anyString(), any()))
                .thenReturn(reactor.core.publisher.Mono.never());

        AzureCloudException e = assertThrows(AzureCloudException.class, () -> new ScaleSetService(azure).runScript(
                instance("3"), OperatingSystemTypes.LINUX, List.of("sleep 3600"), Duration.ofMillis(200)));

        assertThat(e.getMessage(), containsString("Could not run the init script"));
    }

    @Test
    void theInstancesAScaleOutAddsCarryTheSubscriptionAndTheScaleSet() throws Exception {
        when(azure.subscriptionId()).thenReturn("sub");
        when(scaleSet.innerModel().uniqueId()).thenReturn("set-1");
        PagedIterable<VirtualMachineScaleSetVM> first = instances(vm("0"));
        PagedIterable<VirtualMachineScaleSetVM> second = instances(vm("0"), vm("1"));
        when(scaleSet.virtualMachines().list()).thenReturn(first, second);
        when(scaleSets.updateAsync(eq("vmss-rg"), eq("agents"), any()))
                .thenReturn(Mono.just(new VirtualMachineScaleSetInner()));
        List<String> started = new ArrayList<>();

        List<ScaleSetInstance> added = new ScaleSetService(azure).scaleOut("vmss-rg", "agents", 1, TIMEOUT,
                (scaleSetId, before) -> started.add(scaleSetId + " " + before), x -> { });

        assertThat(started, contains("set-1 [0]"));
        assertThat(added, contains(new ScaleSetInstance("sub", "set-1", "vmss-rg", "agents", "1")));
        // the same instance ID in another subscription, or in a scale set created again, is another instance
        assertThat(added.get(0).equals(new ScaleSetInstance("other", "set-1", "vmss-rg", "agents", "1")), is(false));
        assertThat(added.get(0).equals(new ScaleSetInstance("sub", "set-2", "vmss-rg", "agents", "1")), is(false));
    }

    @Test
    void aScaleOutThatCannotBeRecordedDoesNotChangeTheCapacity() throws Exception {
        when(scaleSet.innerModel().uniqueId()).thenReturn("set-1");
        PagedIterable<VirtualMachineScaleSetVM> first = instances(vm("0"));
        when(scaleSet.virtualMachines().list()).thenReturn(first);

        AzureCloudException e = assertThrows(AzureCloudException.class, () -> new ScaleSetService(azure).scaleOut(
                "vmss-rg", "agents", 1, TIMEOUT, (scaleSetId, before) -> {
                    throw new java.io.UncheckedIOException(new java.io.IOException("disk full"));
                }, x -> { }));

        assertThat(e.getMessage(), containsString("Could not start scaling out scale set agents"));
        verify(scaleSets, never()).updateAsync(anyString(), anyString(), any());
    }

    @Test
    void anInstanceOfAScaleSetThatWasCreatedAgainIsNotDeleted() throws Exception {
        when(scaleSet.innerModel().uniqueId()).thenReturn("set-2");

        new ScaleSetService(azure).deleteInstance(new ScaleSetInstance(null, "set-1", "vmss-rg", "agents", "0"));

        verify(azure.virtualMachineScaleSets(), never()).deleteInstances(anyString(), anyString(), any(), anyBoolean());
    }

    @Test
    void aScaleOutWaitsForAnEarlierOneThatAzureIsStillDoing() throws Exception {
        when(scaleSet.innerModel().provisioningState()).thenReturn("Updating", "Updating", "Succeeded");
        // the instance an earlier scale out added late is there before this one starts
        PagedIterable<VirtualMachineScaleSetVM> first = instances(vm("0"));
        PagedIterable<VirtualMachineScaleSetVM> second = instances(vm("0"), vm("1"));
        when(scaleSet.virtualMachines().list()).thenReturn(first, second);
        when(scaleSets.updateAsync(eq("vmss-rg"), eq("agents"), any()))
                .thenReturn(Mono.just(new VirtualMachineScaleSetInner()));
        ScaleSetService service = new ScaleSetService(azure);
        service.setSettlePoll(Duration.ofMillis(10));

        List<ScaleSetInstance> added = service.scaleOut("vmss-rg", "agents", 1, TIMEOUT, x -> { });

        assertThat(added, contains(new ScaleSetInstance("vmss-rg", "agents", "1")));
        verify(azure.virtualMachineScaleSets(), times(3)).getByResourceGroup("vmss-rg", "agents");

        // and gives up at the timeout
        when(scaleSet.innerModel().provisioningState()).thenReturn("Updating");
        AzureCloudException e = assertThrows(AzureCloudException.class,
                () -> service.scaleOut("vmss-rg", "agents", 1, Duration.ofMillis(50), x -> { }));
        assertThat(e.getMessage(), containsString("still being changed"));
    }

    @Test
    void theInstancesAddedSinceAScaleOutStartedAreFoundOnlyInTheSameScaleSet() {
        when(scaleSet.innerModel().uniqueId()).thenReturn("set-1");
        PagedIterable<VirtualMachineScaleSetVM> all = instances(vm("0"), vm("1"), vm("2"));
        when(scaleSet.virtualMachines().list()).thenReturn(all);
        ScaleSetService service = new ScaleSetService(azure);

        assertThat(service.instancesAddedSince("vmss-rg", "agents", "set-1", Set.of("0")),
                contains(new ScaleSetInstance(null, "set-1", "vmss-rg", "agents", "1"),
                        new ScaleSetInstance(null, "set-1", "vmss-rg", "agents", "2")));
        assertThat(service.instancesAddedSince("vmss-rg", "agents", "set-0", Set.of("0")), empty());
    }

    @Test
    void theInstancesAddedSinceAScaleOutStartedAreNotFoundWhileAzureStillChangesTheScaleSet() {
        when(scaleSet.innerModel().uniqueId()).thenReturn("set-1");
        when(scaleSet.innerModel().provisioningState()).thenReturn("Updating");
        PagedIterable<VirtualMachineScaleSetVM> all = instances(vm("0"), vm("1"));
        when(scaleSet.virtualMachines().list()).thenReturn(all);

        // a scale out that timed out can still add instances
        assertThat(new ScaleSetService(azure).instancesAddedSince("vmss-rg", "agents", "set-1", Set.of("0")),
                nullValue());
    }
}
