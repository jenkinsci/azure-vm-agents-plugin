package com.microsoft.azure.vmagent.util;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.is;
import static org.hamcrest.Matchers.nullValue;
import static org.hamcrest.Matchers.startsWith;

import com.azure.core.management.exception.ManagementError;
import com.azure.core.management.exception.ManagementException;
import com.azure.json.JsonProviders;
import com.azure.json.JsonReader;
import com.azure.resourcemanager.resources.models.StatusMessage;
import com.microsoft.azure.vmagent.AzureVMAgentTemplate;
import com.microsoft.azure.vmagent.availability.AvailabilityZone;
import com.microsoft.azure.vmagent.exceptions.AzureCloudException;
import com.microsoft.azure.vmagent.scaleset.UniformScaleSet;
import java.io.IOException;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.concurrent.ExecutionException;
import org.junit.jupiter.api.Test;

class CapacityErrorsTest {

    // as Azure returns them, see the links on CapacityErrors

    private static final String ZONAL_ALLOCATION_FAILED = """
            {"code": "DeploymentFailed",
             "message": "At least one resource deployment operation failed. Please list deployment operations for \
            details. Please see https://aka.ms/arm-deployment-operations for usage details.",
             "details": [{"code": "ZonalAllocationFailed",
                          "message": "Allocation failed. We do not have sufficient capacity for the requested VM size \
            in this zone. Read more about improving likelihood of allocation success at \
            http://aka.ms/allocation-guidance"}]}
            """;

    private static final String SKU_NOT_AVAILABLE = """
            {"code": "InvalidTemplateDeployment",
             "message": "The template deployment 'agent0123' is not valid according to the validation procedure. \
            The tracking id is '00000000-0000-0000-0000-000000000000'. See inner errors for details.",
             "details": [{"code": "SkuNotAvailable",
                          "message": "The requested VM size for resource 'Following SKUs have failed for Capacity \
            Restrictions: Standard_D4s_v5' is currently not available in location 'eastus'. Please try another size \
            or deploy to a different location or zones. See https://aka.ms/azureskunotavailable for details."}]}
            """;

    private static final String OVERCONSTRAINED = """
            {"code": "OverconstrainedZonalAllocationRequest",
             "message": "Allocation failed. VM(s) with the following constraints cannot be allocated, because the \
            condition is too restrictive. Please remove some constraints and try again. Constraints applied are: \
            - Availability Zone - Networking Constraints (such as Accelerated Networking or IPv6) - VM Size"}
            """;

    private static final String QUOTA_EXCEEDED = """
            {"code": "InvalidTemplateDeployment",
             "message": "The template deployment 'agent0123' is not valid according to the validation procedure.",
             "details": [{"code": "QuotaExceeded",
                          "message": "Operation could not be completed as it results in exceeding approved \
            standardDSv5Family Cores quota."}]}
            """;

    private static final String STATUS_MESSAGE = """
            {"status": "Failed",
             "error": {"code": "AllocationFailed",
                       "message": "Allocation failed. We do not have sufficient capacity for the requested VM size in \
            this region. Read more about improving likelihood of allocation success at \
            http://aka.ms/allocation-guidance"}}
            """;

    private static final String FAILED_STATUS_MESSAGE = """
            {"status": "Failed",
             "error": {"code": "OSProvisioningTimedOut",
                       "message": "OS Provisioning for VM 'agent0' did not finish in the allotted time."}}
            """;

    private static ManagementError error(String json) throws IOException {
        try (JsonReader reader = JsonProviders.createReader(json)) {
            return ManagementError.fromJson(reader);
        }
    }

    private static StatusMessage statusMessage(String json) throws IOException {
        try (JsonReader reader = JsonProviders.createReader(json)) {
            return StatusMessage.fromJson(reader);
        }
    }

    private static ManagementException exception(String json) throws IOException {
        ManagementError error = error(json);
        return new ManagementException(error.getMessage(), null, error);
    }

    @Test
    void recognisesCapacityErrorsInDetails() throws IOException {
        assertThat(CapacityErrors.find(error(ZONAL_ALLOCATION_FAILED)), is("ZonalAllocationFailed"));
        assertThat(CapacityErrors.find(error(SKU_NOT_AVAILABLE)), is("SkuNotAvailable"));
        assertThat(CapacityErrors.find(error(OVERCONSTRAINED)), is("OverconstrainedZonalAllocationRequest"));
    }

    @Test
    void recognisesEveryCodeIgnoringCase() {
        for (String code : new String[]{"AllocationFailed", "ZonalAllocationFailed",
                "OverconstrainedAllocationRequest", "OverconstrainedZonalAllocationRequest", "SkuNotAvailable"}) {
            assertThat(CapacityErrors.find(new ManagementError(code, "message")), is(code));
        }
        assertThat(CapacityErrors.find(new ManagementError("allocationfailed", "message")), is("allocationfailed"));
    }

    @Test
    void otherErrorsAreNotCapacityErrors() throws IOException {
        assertThat(CapacityErrors.find(error(QUOTA_EXCEEDED)), nullValue());
        assertThat(CapacityErrors.find(new ManagementError("OperationNotAllowed", "message")), nullValue());
        assertThat(CapacityErrors.find(new ManagementError(null, null)), nullValue());
        assertThat(CapacityErrors.find((ManagementError) null), nullValue());
        // the code, not the message, says what the error is
        assertThat(CapacityErrors.find(new ManagementError("Conflict", "AllocationFailed")), nullValue());
    }

    @Test
    void recognisesCapacityErrorsInDeploymentOperations() throws IOException {
        assertThat(CapacityErrors.findInStatusMessage(statusMessage(STATUS_MESSAGE)), is("AllocationFailed"));
        assertThat(CapacityErrors.findInStatusMessage(statusMessage(FAILED_STATUS_MESSAGE)), nullValue());
        assertThat(CapacityErrors.findInStatusMessage("AllocationFailed"), nullValue());
        assertThat(CapacityErrors.findInStatusMessage(null), nullValue());
    }

    @Test
    void recognisesCapacityErrorsWrappedByProvisioning() throws IOException {
        ManagementException skuNotAvailable = exception(SKU_NOT_AVAILABLE);
        assertThat(CapacityErrors.find(skuNotAvailable), is("SkuNotAvailable"));
        // AzureCloudException drops the error from Azure but keeps its capacity code
        AzureCloudException dropped = AzureCloudException.create(skuNotAvailable);
        assertThat(dropped.getCause(), nullValue());
        assertThat(dropped.getCapacityErrorCode(), is("SkuNotAvailable"));
        // as the planned node sees a failed deployment
        assertThat(CapacityErrors.find(new ExecutionException(dropped)), is("SkuNotAvailable"));
        assertThat(CapacityErrors.find(AzureCloudException.create(new RuntimeException(skuNotAvailable))),
                is("SkuNotAvailable"));
        assertThat(CapacityErrors.find(AzureCloudException.createNoCapacity("AllocationFailed", "failed")),
                is("AllocationFailed"));

        assertThat(CapacityErrors.find(new ExecutionException(AzureCloudException.create(exception(QUOTA_EXCEEDED)))),
                nullValue());
        assertThat(CapacityErrors.find(AzureCloudException.create("Deployment Failed")), nullValue());
        assertThat(CapacityErrors.find((Throwable) null), nullValue());
    }

    @Test
    void statusDetailsSayWhereThereIsNoCapacityAndUntilWhen() {
        AzureVMAgentTemplate template = new AzureVMAgentTemplate("linux", "East US", "Standard_D4s_v5", null, null);
        long until = LocalDateTime.of(2026, 12, 22, 14, 35).atZone(ZoneId.systemDefault()).toInstant()
                .toEpochMilli();

        assertThat(CapacityErrors.statusDetails(template, "AllocationFailed", until, null),
                is("No capacity for Standard_D4s_v5 in East US (AllocationFailed), trying other templates until 14:35"));

        template.setAvailabilityType(new AvailabilityZone("2"));
        assertThat(CapacityErrors.statusDetails(template, "ZonalAllocationFailed", until, "Allocation failed."),
                is("No capacity for Standard_D4s_v5 in zone 2 of East US (ZonalAllocationFailed), trying other "
                        + "templates until 14:35\nAllocation failed."));

        template.setAvailabilityType(new AvailabilityZone(AvailabilityZone.AZURE_SELECTED));
        assertThat(CapacityErrors.statusDetails(template, "SkuNotAvailable", until, ""),
                startsWith("No capacity for Standard_D4s_v5 in East US (SkuNotAvailable)"));

        template.setScaleSet(new UniformScaleSet("agents"));
        assertThat(CapacityErrors.statusDetails(template, "AllocationFailed", until, null),
                is("No capacity for scale set agents (AllocationFailed), trying other templates until 14:35"));
    }
}
