package com.microsoft.azure.vmagent;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.instanceOf;
import static org.hamcrest.Matchers.is;
import static org.hamcrest.Matchers.not;
import static org.hamcrest.Matchers.nullValue;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.microsoft.azure.vmagent.disktype.PerformanceDataDiskType;
import com.microsoft.azure.vmagent.disktype.PremiumSSD;
import com.microsoft.azure.vmagent.disktype.PremiumSSDv2;
import com.microsoft.azure.vmagent.disktype.StandardHDD;
import com.microsoft.azure.vmagent.disktype.UltraDisk;
import hudson.util.FormValidation;
import jenkins.model.Jenkins;
import org.junit.jupiter.api.Test;

class DataDiskTest {

    @Test
    void ultraAndPremiumV2DisksAreDeployedWithoutCaching() {
        assertThat(new DataDisk(64, "ReadOnly", "UltraSSD_LRS").getDeployedDiskCache(), is("None"));
        assertThat(new DataDisk(64, "ReadOnly", "PremiumV2_LRS").getDeployedDiskCache(), is("None"));
        assertThat(new DataDisk(64, "ReadOnly", "Premium_LRS").getDeployedDiskCache(), is("ReadOnly"));
        assertThat(new DataDisk(64, "ReadOnly", "UltraSSD_LRS").isUltra(), is(true));
        assertThat(new DataDisk(64, null, null).isUltra(), is(false));
    }

    @Test
    void aDiskHasTheTypeOfItsSku() {
        DataDisk premium = new DataDisk(64, "ReadOnly", "Premium_LRS");
        assertThat(premium.getDiskType(), instanceOf(PremiumSSD.class));
        assertThat(premium.getDiskType().getDiskCache(), is("ReadOnly"));

        DataDisk ultra = new DataDisk(64, null, "UltraSSD_LRS");
        assertThat(ultra.getDiskType(), instanceOf(UltraDisk.class));
        assertThat(ultra.getDiskType().getSku(), is("UltraSSD_LRS"));

        DataDisk standard = new DataDisk(64);
        assertThat(standard.getDiskType(), instanceOf(StandardHDD.class));
        assertThat(standard.getDiskType().getSku(), is("Standard_LRS"));
        assertThat(standard.getDiskType().getDiskCache(), is("None"));
    }

    @Test
    void onlyPremiumV2AndUltraDisksHavePerformance() {
        assertThat(new DataDisk(64, null, "Premium_LRS").hasPerformance(), is(false));

        DataDisk ultra = new DataDisk(64);
        UltraDisk type = new UltraDisk();
        ultra.setDiskType(type);
        assertThat(ultra.hasPerformance(), is(false));
        type.setThroughputMBps(200);
        assertThat(ultra.hasPerformance(), is(true));
        type.setThroughputMBps(null);
        assertThat(ultra.getDiskType().getThroughputMBps(), nullValue());

        DataDisk v2 = new DataDisk(64);
        PremiumSSDv2 v2Type = new PremiumSSDv2();
        v2Type.setIops(3000);
        v2.setDiskType(v2Type);
        assertThat(v2.getDiskType().getIops(), is(3000));
        assertThat(v2.getDiskType().getSku(), is("PremiumV2_LRS"));
    }

    @Test
    void theIopsAndThroughputMustBePositive() {
        UltraDisk.DescriptorImpl descriptor = new UltraDisk.DescriptorImpl();
        assertThat(descriptor.doCheckIops("5000").kind, is(FormValidation.Kind.OK));
        assertThat(descriptor.doCheckIops("").kind, is(FormValidation.Kind.OK));
        assertThat(descriptor.doCheckIops("0").kind, is(FormValidation.Kind.ERROR));
        assertThat(descriptor.doCheckThroughputMBps("lots").kind, is(FormValidation.Kind.ERROR));
        assertThat(descriptor, instanceOf(PerformanceDataDiskType.PerformanceDataDiskTypeDescriptor.class));
        // and when they are set without the form, such as by configuration as code
        UltraDisk type = new UltraDisk();
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class, () -> type.setIops(-5000));
        assertThat(e.getMessage(), containsString("IOPS"));
        assertThrows(IllegalArgumentException.class, () -> type.setThroughputMBps(0));
    }

    @Test
    void aZoneRedundantDiskSavedBeforeDiskTypesKeepsItsSku() {
        DataDisk disk = (DataDisk) Jenkins.XSTREAM2.fromXML("<com.microsoft.azure.vmagent.DataDisk>"
                + "<diskSize>64</diskSize><diskCache>ReadOnly</diskCache>"
                + "<storageAccountType>Premium_ZRS</storageAccountType></com.microsoft.azure.vmagent.DataDisk>");

        assertThat(disk.getDiskType(), instanceOf(PremiumSSD.class));
        assertThat(disk.getDiskType().getSku(), is("Premium_ZRS"));
        assertThat(disk.getDiskType().getDiskCache(), is("ReadOnly"));
        assertThat(new DataDisk(64, null, "StandardSSD_ZRS").getDiskType().getSku(), is("StandardSSD_ZRS"));
        assertThat(new DataDisk(64, null, "StandardSSD_LRS").getDiskType().getSku(), is("StandardSSD_LRS"));
        // the same type, but zone redundant, is another disk
        assertThat(new DataDisk(64, null, "Premium_ZRS"), not(new DataDisk(64, null, "Premium_LRS")));
    }

    @Test
    void aDiskSavedBeforeDiskTypesIsReadWithTheTypeOfItsSku() {
        DataDisk disk = (DataDisk) Jenkins.XSTREAM2.fromXML("<com.microsoft.azure.vmagent.DataDisk>"
                + "<diskSize>64</diskSize><diskCache>ReadOnly</diskCache>"
                + "<storageAccountType>UltraSSD_LRS</storageAccountType><iops>5000</iops>"
                + "<throughputMBps>200</throughputMBps></com.microsoft.azure.vmagent.DataDisk>");

        assertThat(disk.getDiskType(), instanceOf(UltraDisk.class));
        assertThat(disk.getDiskType().getIops(), is(5000));
        assertThat(disk.getDiskType().getThroughputMBps(), is(200));
        assertThat(disk.getDeployedDiskCache(), is("None"));
        String saved = Jenkins.XSTREAM2.toXML(disk);
        assertThat(saved, containsString("<diskType class=\"com.microsoft.azure.vmagent.disktype.UltraDisk\">"));
        assertThat(saved, not(containsString("<storageAccountType>")));
    }

    @Test
    void theTypeOfANewDiskKeepsTheChangesMadeToIt() {
        DataDisk disk = new DataDisk(64);
        ((com.microsoft.azure.vmagent.disktype.CachedDataDiskType) disk.getDiskType()).setDiskCache("ReadOnly");

        assertThat(disk.getDeployedDiskCache(), is("ReadOnly"));
        // as callers compiled before disk types read them
        assertThat(disk.getDiskCache(), is("ReadOnly"));
        assertThat(disk.getStorageAccountType(), is("Standard_LRS"));
    }
}
