package com.source2deploy.infrastructureservice.sandbox;

import com.fasterxml.jackson.databind.JsonNode;
import com.source2deploy.event.runtime.GroupRuntimeSample.*;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

final class RuntimeMeasurements {
    private static final Pattern MEMORY = Pattern.compile("([0-9]+(?:[.][0-9]+)?)\\s*([KMGT]?i?B)");
    private static final Pattern HTTP = Pattern.compile("\"(?:GET|POST|PUT|DELETE|PATCH|HEAD|OPTIONS) [^\\r\\n]* HTTP/[0-9.]+\" ([1-5][0-9]{2})");
    private static final Pattern SEVERITY = Pattern.compile("\\b(ERROR|FATAL|WARN|WARNING|INFO|DEBUG|TRACE)\\b");

    record Usage(double cpu, long bytes) {}
    record Logs(List<Log> lines, boolean partial) {}
    record Traffic(Counts counts, boolean partial) {}

    private final Instant from;
    private final Instant until;

    RuntimeMeasurements(Instant from, Instant until) {
        this.from = from;
        this.until = until;
    }

    static Usage usage(JsonNode stats) {
        var cpu = stats.path("CPUPerc").asText();
        var memory = MEMORY.matcher(stats.path("MemUsage").asText().split("/",2)[0].trim());
        if (!cpu.endsWith("%") || !memory.matches()) return null;
        try {
            double percent = Double.parseDouble(cpu.substring(0,cpu.length()-1));
            var unit = memory.group(2);
            int power = "BKMGT".indexOf(unit.charAt(0));
            double bytes = Double.parseDouble(memory.group(1))*Math.pow(unit.contains("i") ? 1024 : 1000,power);
            if (power<0 || bytes>Long.MAX_VALUE || percent<0 || !Double.isFinite(percent)) return null;
            return new Usage(percent,Math.round(bytes));
        } catch (NumberFormatException invalid) {
            return null;
        }
    }

    private boolean includes(Instant time) {
        return !time.isBefore(from) && time.isBefore(until);
    }

    Counts probes(JsonNode entries) {
        Counts total = new Counts(0,0,0);
        for (var entry : entries) {
            try {
                var end = Instant.parse(entry.path("End").asText());
                if (!includes(end)) continue;
                long ms = Duration.between(Instant.parse(entry.path("Start").asText()),end).toMillis();
                if (ms>=0) total = total.plus(new Counts(1,entry.path("ExitCode").asInt(-1)==0 ? 0 : 1,ms));
            } catch (java.time.DateTimeException malformed) {
                // Docker health output is never included in the sample.
            }
        }
        return total;
    }

    Logs logs(String output) {
        var entries = new ArrayList<Log>();
        boolean partial = false;
        for (String line : output.lines().toList()) {
            int separator = line.indexOf(' ');
            if (separator<1) continue;
            try {
                var time = Instant.parse(line.substring(0,separator));
                if (!includes(time)) continue;
                var text = line.substring(separator+1);
                var http = HTTP.matcher(text);
                if (http.find()) {
                    int status = Integer.parseInt(http.group(1));
                    entries.add(new Log(time,status>=500 ? Level.ERROR : status>=400 ? Level.WARN : Level.INFO,
                            Kind.HTTP,status));
                } else {
                    String upper = text.toUpperCase(Locale.ROOT);
                    var level = SEVERITY.matcher(upper);
                    var severity = !level.find() ? Level.UNKNOWN : switch (level.group(1)) {
                        case "FATAL","ERROR" -> Level.ERROR;
                        case "WARNING","WARN" -> Level.WARN;
                        case "INFO" -> Level.INFO;
                        default -> Level.DEBUG;
                    };
                    var kind = upper.contains("EXCEPTION") ? Kind.EXCEPTION : upper.contains("STARTED ") ? Kind.STARTUP
                            : upper.contains("SHUTDOWN") ? Kind.SHUTDOWN : Kind.APPLICATION;
                    entries.add(new Log(time,severity,kind,null));
                }
            } catch (java.time.DateTimeException malformed) {
                partial = true;
            }
        }
        if (entries.size()>50) return new Logs(entries.subList(entries.size()-50,entries.size()),true);
        return new Logs(entries,partial);
    }

    // Match both backend and serving address. Both networks can run the same service simultaneously.
    Traffic traffic(String output, String key, String address) {
        Counts total = new Counts(0,0,0);
        int seen = 0;
        for (String line : output.lines().toList()) {
            seen++;
            var fields = line.split(" ",7);
            if (fields.length!=6 || !"s2d-http".equals(fields[1]) || !("app_"+key).equals(fields[2])
                    || !address.equals(fields[3])) continue;
            try {
                if (!includes(Instant.parse(fields[0]))) continue;
                int status = Integer.parseInt(fields[4]);
                long ms = Long.parseLong(fields[5]);
                if (status>=100 && status<=599 && ms>=0 && ms<=Integer.MAX_VALUE)
                    total = total.plus(new Counts(1,status>=500 ? 1 : 0,ms));
            } catch (NumberFormatException | java.time.DateTimeException malformed) {
                // Ignore non-access log lines and invalid durations.
            }
        }
        return new Traffic(total,seen>=2000);
    }
}
