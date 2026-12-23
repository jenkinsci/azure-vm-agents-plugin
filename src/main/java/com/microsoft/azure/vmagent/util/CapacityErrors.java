package com.microsoft.azure.vmagent.util;

import com.azure.core.management.exception.ManagementError;
import com.azure.core.management.exception.ManagementException;
import com.azure.resourcemanager.resources.models.StatusMessage;
import com.microsoft.azure.vmagent.AzureVMAgentTemplate;
import com.microsoft.azure.vmagent.availability.AvailabilityZone;
import com.microsoft.azure.vmagent.exceptions.AzureCloudException;
import com.microsoft.azure.vmagent.scaleset.UniformScaleSet;
import edu.umd.cs.findbugs.annotations.CheckForNull;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.TreeSet;
import java.util.logging.Level;
import java.util.logging.Logger;
import org.apache.commons.lang3.StringUtils;

/**
 * Recognises the errors with which Azure says that it has no capacity for a virtual machine, so that the template is
 * held back for a short while and the next template with the label is tried at once, instead of treating the error
 * like a mistake in the template.
 *
 * @see <a href="https://learn.microsoft.com/en-us/troubleshoot/azure/virtual-machines/windows/allocation-failure">
 *     Allocation failures</a>
 * @see <a href=
 *     "https://learn.microsoft.com/en-us/azure/azure-resource-manager/troubleshooting/error-sku-not-available">
 *     SKU not available</a>
 */
public final class CapacityErrors {

    private static final Logger LOGGER = Logger.getLogger(CapacityErrors.class.getName());

    /** The error codes, compared ignoring case, see the links above. */
    static final Set<String> CODES = Collections.unmodifiableSet(caseInsensitive(
            "AllocationFailed",
            "ZonalAllocationFailed",
            "OverconstrainedAllocationRequest",
            "OverconstrainedZonalAllocationRequest",
            // also when there is no capacity for Spot virtual machines
            "SkuNotAvailable"));

    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("HH:mm", Locale.ROOT);

    private CapacityErrors() {
    }

    private static Set<String> caseInsensitive(String... codes) {
        Set<String> set = new TreeSet<>(String.CASE_INSENSITIVE_ORDER);
        Collections.addAll(set, codes);
        return set;
    }

    /**
     * @param error an error from Azure, such as {@code InvalidTemplateDeployment} or {@code DeploymentFailed}
     * @return the capacity error code of the error or of one of its details, or {@code null} if it has none
     */
    @CheckForNull
    public static String find(@CheckForNull ManagementError error) {
        if (error == null) {
            return null;
        }
        if (error.getCode() != null && CODES.contains(error.getCode())) {
            return error.getCode();
        }
        List<? extends ManagementError> details = error.getDetails();
        if (details != null) {
            for (ManagementError detail : details) {
                String code = find(detail);
                if (code != null) {
                    return code;
                }
            }
        }
        return null;
    }

    /**
     * @param statusMessage the status message of a deployment operation
     * @return the capacity error code of the message, or {@code null} if it has none
     */
    @CheckForNull
    public static String findInStatusMessage(@CheckForNull Object statusMessage) {
        return statusMessage instanceof StatusMessage message ? find(message.error()) : null;
    }

    /**
     * @param error an error from provisioning, which may wrap the error from Azure
     * @return the capacity error code of the error or of one of its causes, or {@code null} if it has none
     */
    @CheckForNull
    public static String find(@CheckForNull Throwable error) {
        Throwable cause = findCause(error);
        return cause == null ? null : code(cause);
    }

    /** @return the error or the first of its causes that has a capacity error code */
    @CheckForNull
    private static Throwable findCause(@CheckForNull Throwable error) {
        Set<Throwable> seen = Collections.newSetFromMap(new IdentityHashMap<>());
        for (Throwable t = error; t != null && seen.add(t); t = t.getCause()) {
            if (code(t) != null) {
                return t;
            }
        }
        return null;
    }

    @CheckForNull
    private static String code(Throwable t) {
        if (t instanceof ManagementException managementException) {
            return find(managementException.getValue());
        }
        if (t instanceof AzureCloudException azureCloudException) {
            return azureCloudException.getCapacityErrorCode();
        }
        return null;
    }

    /**
     * Holds the template back for a while if the error says that Azure has no capacity for it.
     *
     * @param template the template that failed to provision
     * @param error    the error
     * @return whether it was a capacity error, otherwise the caller handles it as before
     */
    public static boolean handle(AzureVMAgentTemplate template, @CheckForNull Throwable error) {
        Throwable cause = findCause(error);
        String code = cause == null ? null : code(cause);
        if (code == null) {
            return false;
        }
        long until = template.retrieveTemplateProvisionStrategy().noCapacity();
        String details = statusDetails(template, code, until, cause.getMessage());
        LOGGER.log(Level.WARNING, "Template {0}: {1}", new Object[]{template.getTemplateName(), details});
        template.setTemplateStatusDetails(details);
        return true;
    }

    /**
     * Records that the template failed to provision: when Azure has no capacity the template is only skipped for a
     * while, see {@link #handle}, otherwise it is marked as failing, as before.
     *
     * @param template the template that failed to provision
     * @param error    the error
     * @param stage    the stage that failed
     */
    public static void recordFailure(AzureVMAgentTemplate template, Exception error, FailureStage stage) {
        if (!handle(template, error)) {
            template.handleTemplateProvisioningFailure(error.getMessage(), stage);
        }
    }

    static String statusDetails(AzureVMAgentTemplate template, String code, long until, @CheckForNull String message) {
        UniformScaleSet scaleSet = template.getScaleSet();
        String what;
        if (scaleSet != null) {
            // a scale set has its own size and zones
            what = "scale set " + scaleSet.getName();
        } else if (template.getAvailabilityType() instanceof AvailabilityZone zone
                && StringUtils.isNotBlank(zone.getZone()) && !AvailabilityZone.AZURE_SELECTED.equals(zone.getZone())) {
            what = template.getVirtualMachineSize() + " in zone " + zone.getZone() + " of " + template.getLocation();
        } else {
            what = template.getVirtualMachineSize() + " in " + template.getLocation();
        }
        String details = String.format("No capacity for %s (%s), trying other templates until %s", what, code,
                time(until));
        return StringUtils.isBlank(message) ? details : details + "\n" + message;
    }

    private static String time(long millis) {
        return TIME.format(Instant.ofEpochMilli(millis).atZone(ZoneId.systemDefault()));
    }
}
