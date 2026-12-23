package com.microsoft.azure.vmagent;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.instanceOf;
import static org.hamcrest.Matchers.is;
import static org.hamcrest.Matchers.nullValue;
import static org.hamcrest.Matchers.startsWith;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.RETURNS_DEEP_STUBS;
import static org.mockito.Mockito.doNothing;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.azure.core.http.rest.PagedIterable;
import com.azure.core.management.exception.ManagementError;
import com.azure.core.management.exception.ManagementException;
import com.azure.json.JsonProviders;
import com.azure.json.JsonReader;
import com.azure.resourcemanager.AzureResourceManager;
import com.azure.resourcemanager.resources.models.Deployment;
import com.azure.resourcemanager.resources.models.DeploymentOperation;
import com.azure.resourcemanager.resources.models.StatusMessage;
import com.microsoft.azure.vmagent.exceptions.AzureCloudException;
import hudson.model.Label;
import hudson.slaves.Cloud;
import hudson.slaves.NodeProvisioner;
import java.io.IOException;
import java.util.Collection;
import java.util.List;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Test;
import org.jvnet.hudson.test.JenkinsRule;
import org.jvnet.hudson.test.junit.jupiter.WithJenkins;

/** When Azure has no capacity for a template, the next template with the label is used at once. */
@WithJenkins
class CapacityFallbackTest {

    private static Cloud.CloudState linux() {
        return new Cloud.CloudState(Label.get("linux"), 0);
    }

    private final AtomicLong now = new AtomicLong(1_000_000L);

    private AzureVMAgentTemplate template(String name) {
        AzureVMAgentTemplate template = new AzureVMAgentTemplate(name, "East US", "Standard_D4s_v5", null, null);
        template.setLabels("linux");
        template.retrieveTemplateProvisionStrategy().setClock(now::get);
        template.retrieveTemplateProvisionStrategy().success();
        return template;
    }

    /** A cloud that deploys from the first template, with Azure failing with the error, and plans the second. */
    private static AzureVMCloud cloud(AzureVMAgentTemplate first, AzureVMAgentTemplate second, Exception error)
            throws Exception {
        AzureVMCloud cloud = spy(new AzureVMCloud("azure", null, null));
        cloud.setVmTemplates(List.of(first, second));
        AzureVMManagementServiceDelegate delegate = mock(AzureVMManagementServiceDelegate.class);
        when(delegate.createDeployment(first, 1)).thenThrow(error);
        doReturn(delegate).when(cloud).getServiceDelegate();
        doNothing().when(cloud).doProvision(anyInt(), anyList(), eq(second));
        return cloud;
    }

    /** The error with which Azure refuses a deployment. */
    private static ManagementException azureError(String code, String message) throws IOException {
        try (JsonReader reader = JsonProviders.createReader("""
                {"code": "InvalidTemplateDeployment",
                 "message": "The template deployment is not valid according to the validation procedure.",
                 "details": [{"code": "%s", "message": "%s"}]}""".formatted(code, message))) {
            ManagementError error = ManagementError.fromJson(reader);
            return new ManagementException(error.getMessage(), null, error);
        }
    }

    /** Provisions an agent, which the first template fails to deploy. */
    private static void failToProvision(AzureVMCloud cloud) {
        Collection<NodeProvisioner.PlannedNode> planned = cloud.provision(linux(), 1);
        assertThat(planned, hasSize(1));
        // the work is not lost: the planned node fails, so the node provisioner asks the cloud again
        ExecutionException failure = assertThrows(ExecutionException.class,
                () -> planned.iterator().next().future.get());
        assertThat(failure.getCause(), instanceOf(AzureCloudException.class));
    }

    @Test
    void noCapacityFallsBackToTheNextTemplateAtOnce(JenkinsRule j) throws Exception {
        AzureVMAgentTemplate first = template("first");
        AzureVMAgentTemplate second = template("second");
        AzureVMCloud cloud = cloud(first, second, AzureCloudException.create(azureError("SkuNotAvailable",
                "The requested VM size Standard_D4s_v5 is currently not available in location 'eastus'.")));

        failToProvision(cloud);

        ProvisionStrategy strategy = first.retrieveTemplateProvisionStrategy();
        assertThat(strategy.isNoCapacity(), is(true));
        // not a failure of the template, which needs no verifying again
        assertThat(strategy.isVerifiedPass(), is(true));
        assertThat(first.isProvisioningFailing(), is(true));
        assertThat(first.getTemplateStatusDetails(), startsWith(
                "No capacity for Standard_D4s_v5 in East US (SkuNotAvailable), trying other templates until "));

        // asked again for the same work, the cloud uses the next template with the label
        assertThat(cloud.canProvision(linux()), is(true));
        cloud.provision(linux(), 1);
        verify(cloud, times(1)).doProvision(anyInt(), anyList(), eq(first));
        verify(cloud).doProvision(eq(1), anyList(), eq(second));

        // still within the back-off
        now.addAndGet(ProvisionStrategy.NO_CAPACITY_BACKOFF - 1);
        assertThat(strategy.isEnabled(), is(false));
    }

    @Test
    void templateIsTriedAgainAfterTheBackOff(JenkinsRule j) throws Exception {
        AzureVMAgentTemplate first = template("first");
        AzureVMAgentTemplate second = template("second");
        AzureVMCloud cloud = cloud(first, second, AzureCloudException.create(azureError("ZonalAllocationFailed",
                "Allocation failed. We do not have sufficient capacity for the requested VM size in this zone.")));

        failToProvision(cloud);
        now.addAndGet(ProvisionStrategy.NO_CAPACITY_BACKOFF);

        assertThat(first.retrieveTemplateProvisionStrategy().isNoCapacity(), is(false));
        assertThat(first.isProvisioningFailing(), is(false));
        failToProvision(cloud);
        verify(cloud, times(2)).doProvision(anyInt(), anyList(), eq(first));
        verify(cloud, never()).doProvision(anyInt(), anyList(), eq(second));
    }

    @Test
    void otherErrorsAreHandledAsBefore(JenkinsRule j) throws Exception {
        AzureVMAgentTemplate first = template("first");
        AzureVMAgentTemplate second = template("second");
        AzureVMCloud cloud = cloud(first, second, AzureCloudException.create(azureError("QuotaExceeded",
                "Operation could not be completed as it results in exceeding approved Total Regional Cores quota.")));

        failToProvision(cloud);

        ProvisionStrategy strategy = first.retrieveTemplateProvisionStrategy();
        assertThat(strategy.isNoCapacity(), is(false));
        assertThat(strategy.isVerifiedFailed(), is(true));
        assertThat(first.getTemplateStatusDetails(), startsWith(AzureCloudException.class.getName() + ": "
                + "The template deployment is not valid"));
    }

    @Test
    void successClearsTheBackOff(JenkinsRule j) {
        ProvisionStrategy strategy = template("first").retrieveTemplateProvisionStrategy();
        strategy.noCapacity();
        assertThat(strategy.isEnabled(), is(false));

        strategy.success();

        assertThat(strategy.isNoCapacity(), is(false));
        assertThat(strategy.isEnabled(), is(true));
    }

    @Test
    void backOffDoesNotGrowLikeTheFailureInterval(JenkinsRule j) {
        ProvisionStrategy strategy = template("first").retrieveTemplateProvisionStrategy();

        assertThat(strategy.noCapacity(), is(now.get() + ProvisionStrategy.NO_CAPACITY_BACKOFF));
        // every planned node of a deployment reports the failure
        assertThat(strategy.noCapacity(), is(now.get() + ProvisionStrategy.NO_CAPACITY_BACKOFF));
        now.addAndGet(ProvisionStrategy.NO_CAPACITY_BACKOFF);
        assertThat(strategy.isEnabled(), is(true));
        assertThat(strategy.isVerifiedPass(), is(true));
    }

    @Test
    void failedDeploymentOperationWithoutCapacityIsRecognised(JenkinsRule j) throws Exception {
        AzureVMAgentTemplate template = template("first");
        AzureVMCloud cloud = spy(new AzureVMCloud("azure", null, null));
        cloud.setVmTemplates(List.of(template));
        AzureResourceManager azure = mock(AzureResourceManager.class, RETURNS_DEEP_STUBS);
        doReturn(azure).when(cloud).getAzureClient();
        Deployment deployment = mock(Deployment.class, RETURNS_DEEP_STUBS);
        when(azure.deployments().getByResourceGroup(template.getResourceGroupName(), "deployment"))
                .thenReturn(deployment);
        DeploymentOperation operation = mock(DeploymentOperation.class, RETURNS_DEEP_STUBS);
        when(operation.targetResource().resourceName()).thenReturn("agent0");
        when(operation.targetResource().resourceType()).thenReturn("Microsoft.Compute/virtualMachines");
        when(operation.provisioningState()).thenReturn("Failed");
        when(operation.statusCode()).thenReturn("Conflict");
        StatusMessage statusMessage;
        try (JsonReader reader = JsonProviders.createReader("""
                {"status": "Failed", "error": {"code": "AllocationFailed", "message": "Allocation failed. We do not \
                have sufficient capacity for the requested VM size in this region."}}""")) {
            statusMessage = StatusMessage.fromJson(reader);
        }
        when(operation.statusMessage()).thenReturn(statusMessage);
        @SuppressWarnings("unchecked")
        PagedIterable<DeploymentOperation> operations = mock(PagedIterable.class);
        when(operations.iterator()).thenAnswer(invocation -> List.of(operation).iterator());
        when(deployment.deploymentOperations().list()).thenReturn(operations);

        AzureCloudException e = assertThrows(AzureCloudException.class,
                () -> cloud.createProvisionedAgent(null, template, "agent0", "deployment"));

        assertThat(e.getCapacityErrorCode(), is("AllocationFailed"));
        assertThat(e.getMessage(), is("Deployment Failed: Microsoft.Compute/virtualMachines:agent0 - Conflict - "
                + "Allocation failed. We do not have sufficient capacity for the requested VM size in this region."));

        when(operation.statusMessage()).thenReturn(null);
        e = assertThrows(AzureCloudException.class,
                () -> cloud.createProvisionedAgent(null, template, "agent0", "deployment"));
        assertThat(e.getCapacityErrorCode(), nullValue());
    }
}
