package com.Brafurries.API.admin.dto;

import java.util.List;

/** Stable analytical contract. Null means unknown/incomparable, NEVER zero. */
public final class AdminCanonicalMetricsDtos {
    private AdminCanonicalMetricsDtos() {}

    public record DailySnapshot(
        String date,
        Long brafurriesMembers,
        Long coddyReach,
        Long reconciledServers,
        Long activeServers,
        String sampledAt
    ) {}

    /** failures: unexpected command errors (coddy_command_incidents); null when not tracked that day. */
    public record CommandDay(String date, Long executions, Long failures) {}
    public record CommandRanking(String command, long executions) {}
    /** failurePercent = failures / (executions + failures); null when executions are not tracked. */
    public record FailureRanking(String command, long failures, long affectedMembers, Long executions, Double failurePercent) {}

    public record Summary(
        Long brafurriesMembers,
        Long brafurriesDelta,
        Long coddyReach,
        Long coddyReachDelta,
        long reconciledServers,
        long activeServers,
        Long commandsExecuted,
        boolean commandCoverageComplete,
        Long previousCommandsExecuted,
        Double commandsGrowthPercent,
        Long commandsFailed,
        boolean failureCoverageComplete,
        Double failurePercent
    ) {}

    public record Report(
        String period,
        String startDate,
        String endDate,
        String commandTrackingSince,
        String snapshotTrackingSince,
        String lastSnapshotAt,
        Summary summary,
        List<DailySnapshot> dailySnapshots,
        List<CommandDay> commandUsage,
        List<CommandRanking> topCommands,
        String failureTrackingSince,
        List<FailureRanking> topFailures
    ) {}
}
