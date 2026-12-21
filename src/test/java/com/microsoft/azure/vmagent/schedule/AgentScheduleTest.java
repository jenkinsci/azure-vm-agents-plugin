package com.microsoft.azure.vmagent.schedule;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.contains;
import static org.hamcrest.Matchers.is;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.time.DayOfWeek;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.List;
import org.junit.jupiter.api.Test;

class AgentScheduleTest {

    private static final ZoneId UTC = ZoneId.of("UTC");

    // 2026-12-21 is a Monday
    private static ZonedDateTime at(int day, int hour, int minute) {
        return ZonedDateTime.of(2026, 12, day, hour, minute, 0, 0, UTC);
    }

    private static AgentSchedule schedule(int minimum, String days, String from, String to) {
        AgentSchedule schedule = new AgentSchedule(minimum, from, to);
        schedule.setDays(days);
        schedule.setTimeZone("UTC");
        return schedule;
    }

    @Test
    void windowIncludesStartAndExcludesEnd() {
        AgentSchedule schedule = schedule(2, "Mon-Fri", "08:00", "18:00");
        assertThat(schedule.isActive(at(21, 7, 59)), is(false));
        assertThat(schedule.isActive(at(21, 8, 0)), is(true));
        assertThat(schedule.isActive(at(21, 17, 59)), is(true));
        assertThat(schedule.isActive(at(21, 18, 0)), is(false));
        assertThat(schedule.isActive(at(25, 12, 0)), is(true)); // Friday
        assertThat(schedule.isActive(at(26, 12, 0)), is(false)); // Saturday
    }

    @Test
    void windowEndingAfterMidnightBelongsToTheDayItStarts() {
        AgentSchedule schedule = schedule(1, "Fri", "22:00", "06:00");
        assertThat(schedule.isActive(at(25, 21, 59)), is(false));
        assertThat(schedule.isActive(at(25, 23, 0)), is(true));
        assertThat(schedule.isActive(at(26, 5, 59)), is(true)); // Saturday morning
        assertThat(schedule.isActive(at(26, 6, 0)), is(false));
        assertThat(schedule.isActive(at(25, 3, 0)), is(false)); // Friday morning belongs to Thursday
        assertThat(schedule.isActive(at(26, 23, 0)), is(false));
    }

    @Test
    void emptyTimesMeanTheWholeDay() {
        AgentSchedule weekend = schedule(1, "Sat,Sun", null, null);
        assertThat(weekend.isActive(at(26, 0, 0)), is(true));
        assertThat(weekend.isActive(at(27, 23, 59)), is(true));
        assertThat(weekend.isActive(at(28, 0, 0)), is(false));
        assertThat(schedule(1, null, null, null).isActive(at(23, 13, 0)), is(true));
        assertThat(schedule(1, null, "09:00", null).isActive(at(23, 23, 59)), is(true));
        assertThat(schedule(1, null, "09:00", null).isActive(at(23, 8, 0)), is(false));
    }

    @Test
    void timeZoneOfTheWindowIsUsed() {
        AgentSchedule schedule = schedule(1, "Mon", "08:00", "09:00");
        schedule.setTimeZone("America/New_York");
        assertThat(schedule.isActive(at(21, 8, 30)), is(false));
        assertThat(schedule.isActive(at(21, 13, 30)), is(true));
    }

    @Test
    void invalidScheduleIsNeverActive() {
        assertThat(schedule(1, "Funday", null, null).isActive(at(21, 12, 0)), is(false));
        assertThat(schedule(1, null, "8am", null).isActive(at(21, 12, 0)), is(false));
        AgentSchedule badZone = schedule(1, null, null, null);
        badZone.setTimeZone("Mars/Olympus");
        assertThat(badZone.isActive(at(21, 12, 0)), is(false));
    }

    @Test
    void parsesDaysAndTimes() {
        assertThat(AgentSchedule.parseDays("fri-mon"),
                contains(DayOfWeek.MONDAY, DayOfWeek.FRIDAY, DayOfWeek.SATURDAY, DayOfWeek.SUNDAY));
        assertThat(AgentSchedule.parseDays(" Tuesday , THU "), contains(DayOfWeek.TUESDAY, DayOfWeek.THURSDAY));
        assertThrows(IllegalArgumentException.class, () -> AgentSchedule.parseDays("Mon-Tue-Wed"));
        assertThrows(IllegalArgumentException.class, () -> AgentSchedule.parseDays("Mon,"));
        assertThat(AgentSchedule.parseTime("8:30").toString(), is("08:30"));
    }

    @Test
    void largestMinimumOfTheOpenWindowsApplies() {
        List<AgentSchedule> schedules = List.of(
                schedule(5, "Mon-Fri", "08:00", "18:00"),
                schedule(2, null, null, null),
                schedule(9, "Sat", null, null));
        assertThat(AgentSchedule.minimumAgents(schedules, at(21, 12, 0)), is(5));
        assertThat(AgentSchedule.minimumAgents(schedules, at(21, 20, 0)), is(2));
        assertThat(AgentSchedule.minimumAgents(null, at(21, 12, 0)), is(0));
    }
}
