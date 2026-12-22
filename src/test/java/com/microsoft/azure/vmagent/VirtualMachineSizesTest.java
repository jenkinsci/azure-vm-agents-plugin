package com.microsoft.azure.vmagent;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.contains;
import static org.hamcrest.Matchers.containsInAnyOrder;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.RETURNS_DEEP_STUBS;
import static org.mockito.Mockito.doNothing;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.azure.core.http.rest.PagedFlux;
import com.azure.core.http.rest.PagedIterable;
import com.azure.core.http.rest.PagedResponseBase;
import com.azure.core.management.exception.ManagementException;
import com.azure.resourcemanager.AzureResourceManager;
import com.azure.resourcemanager.compute.models.VirtualMachineSize;
import java.util.List;
import org.junit.jupiter.api.Test;
import reactor.core.publisher.Mono;

class VirtualMachineSizesTest {

    @Test
    void offersCommonSizesWhenTheLocationIsNotChosen() {
        AzureVMManagementServiceDelegate delegate = AzureVMManagementServiceDelegate.getInstance(
                mock(AzureResourceManager.class), "sizes-unset");

        assertThat(delegate.getVMSizes(""),
                containsInAnyOrder(AzureVMManagementServiceDelegate.COMMON_VM_SIZES.toArray()));
    }

    @Test
    void offersCommonSizesWhenTheSizesOfALocationCannotBeListed() {
        AzureResourceManager azure = mock(AzureResourceManager.class, RETURNS_DEEP_STUBS);
        when(azure.virtualMachines().sizes().listByRegion("Sweden Central"))
                .thenThrow(new ManagementException("unavailable", null));
        AzureVMManagementServiceDelegate delegate = AzureVMManagementServiceDelegate.getInstance(
                azure, "sizes-unavailable");

        assertThat(delegate.getVMSizes("Sweden Central"),
                containsInAnyOrder(AzureVMManagementServiceDelegate.COMMON_VM_SIZES.toArray()));
    }

    @Test
    void triesAgainAfterTheSizesOfALocationCouldNotBeListed() {
        AzureResourceManager azure = mock(AzureResourceManager.class, RETURNS_DEEP_STUBS);
        VirtualMachineSize size = mock(VirtualMachineSize.class);
        when(size.name()).thenReturn("Standard_F2s_v2");
        PagedIterable<VirtualMachineSize> sizes = new PagedIterable<>(
                new PagedFlux<>(() -> Mono.just(new PagedResponseBase<Void, VirtualMachineSize>(
                        null, 200, null, List.of(size), null, null))));
        when(azure.virtualMachines().sizes().listByRegion("Norway East"))
                .thenThrow(new ManagementException("unavailable", null))
                .thenReturn(sizes);
        AzureVMManagementServiceDelegate delegate = AzureVMManagementServiceDelegate.getInstance(
                azure, "sizes-recovered");

        assertThat(delegate.getVMSizes("Norway East"),
                containsInAnyOrder(AzureVMManagementServiceDelegate.COMMON_VM_SIZES.toArray()));
        assertThat(delegate.getVMSizes("Norway East"), contains("Standard_F2s_v2"));
    }

    @Test
    void terminatesAFailedVirtualMachineWithTheTemplatesStorageAuthentication() throws Exception {
        AzureVMManagementServiceDelegate delegate = spy(AzureVMManagementServiceDelegate.getInstance(
                mock(AzureResourceManager.class), "terminate-entra-id"));
        doNothing().when(delegate).terminateVirtualMachine(anyString(), anyString(), anyBoolean());
        AzureVMAgentTemplate template = mock(AzureVMAgentTemplate.class);
        when(template.getResourceGroupName()).thenReturn("agents-rg");
        when(template.isUseEntraIdForStorageAccount()).thenReturn(true);
        when(template.getUsePrivateIP()).thenReturn(false);

        delegate.terminateVirtualMachine("agent-1", template);

        verify(delegate).terminateVirtualMachine("agent-1", "agents-rg", true);
    }
}
