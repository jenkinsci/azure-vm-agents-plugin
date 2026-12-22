package com.microsoft.azure.vmagent.disktype;

import edu.umd.cs.findbugs.annotations.CheckForNull;
import hudson.util.FormValidation;
import org.apache.commons.lang3.StringUtils;
import org.kohsuke.stapler.DataBoundSetter;
import org.kohsuke.stapler.QueryParameter;
import org.kohsuke.stapler.verb.POST;

/**
 * A type of disk whose IOPS and throughput are set apart from its size, and that has no caching.
 */
public abstract class PerformanceDataDiskType extends DataDiskType {

    private static final long serialVersionUID = 1L;

    private Integer iops;

    private Integer throughputMBps;

    @Override
    @CheckForNull
    public Integer getIops() {
        return iops;
    }

    @DataBoundSetter
    public void setIops(Integer iops) {
        this.iops = positive(iops, "IOPS");
    }

    @Override
    @CheckForNull
    public Integer getThroughputMBps() {
        return throughputMBps;
    }

    @DataBoundSetter
    public void setThroughputMBps(Integer throughputMBps) {
        this.throughputMBps = positive(throughputMBps, "throughput");
    }

    /**
     * Configuration as code doesn't check its values as the form does, so a value that isn't positive is refused
     * rather than taken as the default.
     */
    private static Integer positive(@CheckForNull Integer value, String name) {
        if (value != null && value <= 0) {
            throw new IllegalArgumentException("The " + name + " of a disk must be greater than 0, or not set for the"
                    + " default, not " + value);
        }
        return value;
    }

    /**
     * The descriptor of a type of disk whose performance can be set.
     */
    public abstract static class PerformanceDataDiskTypeDescriptor extends DataDiskTypeDescriptor {

        @POST
        @SuppressWarnings("lgtm[jenkins/no-permission-check]") // only checks the number
        public FormValidation doCheckIops(@QueryParameter String value) {
            return checkPerformance(value);
        }

        @POST
        @SuppressWarnings("lgtm[jenkins/no-permission-check]") // only checks the number
        public FormValidation doCheckThroughputMBps(@QueryParameter String value) {
            return checkPerformance(value);
        }

        static FormValidation checkPerformance(String value) {
            if (StringUtils.isBlank(value)) {
                return FormValidation.ok();
            }
            try {
                if (Integer.parseInt(value.trim()) >= 1) {
                    return FormValidation.ok();
                }
            } catch (NumberFormatException e) {
                // reported below
            }
            return FormValidation.error("Must be a whole number greater than 0, or empty for the default");
        }
    }
}
