package com.microsoft.azure.vmagent;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.containsInAnyOrder;
import static org.mockito.Mockito.RETURNS_DEEP_STUBS;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.azure.core.management.exception.ManagementException;
import com.azure.resourcemanager.AzureResourceManager;
import org.junit.jupiter.api.Test;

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
}
