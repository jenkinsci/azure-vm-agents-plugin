package com.microsoft.azure.vmagent.schedule;

import edu.umd.cs.findbugs.annotations.CheckForNull;
import edu.umd.cs.findbugs.annotations.NonNull;
import hudson.Extension;
import hudson.Util;
import hudson.model.AbstractDescribableImpl;
import hudson.model.AutoCompletionCandidates;
import hudson.model.Descriptor;
import hudson.util.FormValidation;
import jenkins.model.Jenkins;
import org.jenkinsci.Symbol;
import org.kohsuke.stapler.DataBoundConstructor;
import org.kohsuke.stapler.DataBoundSetter;
import org.kohsuke.stapler.QueryParameter;
import org.kohsuke.stapler.verb.POST;

import java.io.Serializable;
import java.time.DateTimeException;
import java.time.DayOfWeek;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.format.DateTimeParseException;
import java.time.format.TextStyle;
import java.util.Collection;
import java.util.Comparator;
import java.util.EnumSet;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;

/**
 * A minimum number of agents of a template that is kept during a weekly time window, for example on weekdays from
 * 08:00 to 18:00, so that builds do not wait for virtual machines to be created.
 */
public class AgentSchedule extends AbstractDescribableImpl<AgentSchedule> implements Serializable {

    private static final long serialVersionUID = 1L;

    private final int minimumAgents;

    private final String from;

    private final String to;

    private String days;

    private String timeZone;

    @DataBoundConstructor
    public AgentSchedule(int minimumAgents, String from, String to) {
        this.minimumAgents = Math.max(minimumAgents, 0);
        this.from = Util.fixEmptyAndTrim(from);
        this.to = Util.fixEmptyAndTrim(to);
    }

    public int getMinimumAgents() {
        return minimumAgents;
    }

    public String getFrom() {
        return from;
    }

    public String getTo() {
        return to;
    }

    /**
     * @return the days the window starts on, such as {@code Mon-Fri} or {@code Sat, Sun}, or {@code null} for every
     *     day.
     */
    public String getDays() {
        return days;
    }

    @DataBoundSetter
    public void setDays(String days) {
        this.days = Util.fixEmptyAndTrim(days);
    }

    /**
     * @return the time zone of the window, or {@code null} for the time zone of the controller.
     */
    public String getTimeZone() {
        return timeZone;
    }

    @DataBoundSetter
    public void setTimeZone(String timeZone) {
        this.timeZone = Util.fixEmptyAndTrim(timeZone);
    }

    /**
     * Whether the window is open. The window includes {@code from} and excludes {@code to}. When {@code to} is not
     * after {@code from} the window ends the next day, so it still belongs to the day it started on. A window without
     * {@code from} starts at midnight, and one without {@code to} ends at midnight.
     *
     * @param now the current time
     * @return whether the window is open at that time; a schedule that is not valid is never open
     */
    public boolean isActive(ZonedDateTime now) {
        try {
            ZonedDateTime local = now.withZoneSameInstant(zone());
            LocalTime start = from == null ? LocalTime.MIDNIGHT : parseTime(from);
            LocalTime end = to == null ? LocalTime.MIDNIGHT : parseTime(to);
            Set<DayOfWeek> startDays = parseDays(days);
            LocalTime time = local.toLocalTime();
            if (start.isBefore(end)) {
                return startDays.contains(local.getDayOfWeek()) && !time.isBefore(start) && time.isBefore(end);
            }
            // the window ends the next day, or at midnight
            return startDays.contains(local.getDayOfWeek()) && !time.isBefore(start)
                    || startDays.contains(local.getDayOfWeek().minus(1)) && time.isBefore(end);
        } catch (IllegalArgumentException | DateTimeException e) {
            return false;
        }
    }

    private ZoneId zone() {
        return timeZone == null ? ZoneId.systemDefault() : ZoneId.of(timeZone);
    }

    /**
     * @param schedules the schedules of a retention strategy, may be {@code null}
     * @param now       the current time
     * @return the largest minimum of the windows that are open, or 0
     */
    public static int minimumAgents(@CheckForNull Collection<AgentSchedule> schedules, ZonedDateTime now) {
        int minimum = 0;
        if (schedules != null) {
            for (AgentSchedule schedule : schedules) {
                if (schedule.isActive(now)) {
                    minimum = Math.max(minimum, schedule.getMinimumAgents());
                }
            }
        }
        return minimum;
    }

    static LocalTime parseTime(String value) {
        try {
            return LocalTime.parse(value.length() == "H:mm".length() ? "0" + value : value);
        } catch (DateTimeParseException e) {
            throw new IllegalArgumentException(Messages.AgentSchedule_InvalidTime(value), e);
        }
    }

    /**
     * Parses days such as {@code Mon-Fri}, {@code Sat, Sun} or {@code monday}. A range may wrap around the end of the
     * week, as in {@code Fri-Mon}.
     */
    static Set<DayOfWeek> parseDays(@CheckForNull String value) {
        if (value == null || value.isBlank()) {
            return EnumSet.allOf(DayOfWeek.class);
        }
        Set<DayOfWeek> result = EnumSet.noneOf(DayOfWeek.class);
        for (String part : value.split(",", -1)) {
            String[] range = part.split("-", -1);
            if (range.length > 2) {
                throw new IllegalArgumentException(Messages.AgentSchedule_InvalidDays(value));
            }
            DayOfWeek first = parseDay(range[0], value);
            DayOfWeek last = range.length == 2 ? parseDay(range[1], value) : first;
            for (DayOfWeek day = first; ; day = day.plus(1)) {
                result.add(day);
                if (day == last) {
                    break;
                }
            }
        }
        return result;
    }

    private static DayOfWeek parseDay(String day, String value) {
        String name = day.trim();
        for (DayOfWeek candidate : DayOfWeek.values()) {
            if (candidate.name().equalsIgnoreCase(name)
                    || candidate.getDisplayName(TextStyle.SHORT, Locale.ENGLISH).equalsIgnoreCase(name)) {
                return candidate;
            }
        }
        throw new IllegalArgumentException(Messages.AgentSchedule_InvalidDays(value));
    }

    @Override
    public boolean equals(Object o) {
        return this == o || o instanceof AgentSchedule that && minimumAgents == that.minimumAgents
                && Objects.equals(from, that.from) && Objects.equals(to, that.to)
                && Objects.equals(days, that.days) && Objects.equals(timeZone, that.timeZone);
    }

    @Override
    public int hashCode() {
        return Objects.hash(minimumAgents, from, to, days, timeZone);
    }

    @Override
    public String toString() {
        return "AgentSchedule{minimumAgents=" + minimumAgents + ", days=" + days + ", from=" + from + ", to=" + to
                + ", timeZone=" + timeZone + "}";
    }

    @Extension
    @Symbol("schedule")
    public static class DescriptorImpl extends Descriptor<AgentSchedule> {

        @NonNull
        @Override
        public String getDisplayName() {
            return Messages.AgentSchedule_DisplayName();
        }

        @POST
        public FormValidation doCheckMinimumAgents(@QueryParameter String value) {
            Jenkins.get().checkPermission(Jenkins.ADMINISTER);
            return FormValidation.validateNonNegativeInteger(value);
        }

        @POST
        public FormValidation doCheckFrom(@QueryParameter String value) {
            Jenkins.get().checkPermission(Jenkins.ADMINISTER);
            return checkTime(value);
        }

        @POST
        public FormValidation doCheckTo(@QueryParameter String value) {
            Jenkins.get().checkPermission(Jenkins.ADMINISTER);
            return checkTime(value);
        }

        @POST
        public FormValidation doCheckDays(@QueryParameter String value) {
            Jenkins.get().checkPermission(Jenkins.ADMINISTER);
            try {
                parseDays(value);
                return FormValidation.ok();
            } catch (IllegalArgumentException e) {
                return FormValidation.error(e.getMessage());
            }
        }

        /**
         * The time zones Java knows whose name contains what the user typed, ignoring case and treating spaces as
         * underscores, so {@code london} finds {@code Europe/London} and {@code new york} finds
         * {@code America/New_York}. Those that start with it come first. Other forms {@link ZoneId#of} accepts, such
         * as {@code +01:00}, can still be typed.
         */
        @POST
        public AutoCompletionCandidates doAutoCompleteTimeZone(@QueryParameter String value) {
            AutoCompletionCandidates candidates = new AutoCompletionCandidates();
            String typed = Util.fixEmptyAndTrim(value);
            if (typed == null || !Jenkins.get().hasPermission(Jenkins.ADMINISTER)) {
                return candidates;
            }
            String search = typed.toLowerCase(Locale.ROOT).replace(' ', '_');
            ZoneId.getAvailableZoneIds().stream()
                    .filter(zone -> zone.toLowerCase(Locale.ROOT).contains(search))
                    .sorted(Comparator.comparing((String zone) -> !startsWith(zone, search))
                            .thenComparing(zone -> !startsWith(zone.substring(zone.lastIndexOf('/') + 1), search))
                            .thenComparing(Comparator.naturalOrder()))
                    .forEach(candidates::add);
            return candidates;
        }

        private static boolean startsWith(String zone, String search) {
            return zone.toLowerCase(Locale.ROOT).startsWith(search);
        }

        @POST
        public FormValidation doCheckTimeZone(@QueryParameter String value) {
            Jenkins.get().checkPermission(Jenkins.ADMINISTER);
            if (Util.fixEmptyAndTrim(value) == null) {
                return FormValidation.ok(Messages.AgentSchedule_ControllerTimeZone(ZoneId.systemDefault()));
            }
            try {
                ZoneId.of(value.trim());
                return FormValidation.ok();
            } catch (DateTimeException e) {
                return FormValidation.error(Messages.AgentSchedule_InvalidTimeZone(value));
            }
        }

        private static FormValidation checkTime(String value) {
            if (Util.fixEmptyAndTrim(value) == null) {
                return FormValidation.ok();
            }
            try {
                parseTime(value.trim());
                return FormValidation.ok();
            } catch (IllegalArgumentException e) {
                return FormValidation.error(e.getMessage());
            }
        }
    }
}
