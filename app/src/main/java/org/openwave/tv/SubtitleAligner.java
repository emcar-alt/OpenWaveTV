package org.openwave.tv;

/**
 * Finds the caption delay that best matches speech activity (from {@link SpeechTap}) with the
 * times the captions are on screen, by correlating the two over a +/- 40 second range.
 */
final class SubtitleAligner {
    static final class Result {
        long delayMs; double score, runnerUp; boolean confident; int seconds; String problem = "";
    }

    static Result align(SpeechTap tap, SrtSubtitles subs) {
        Result r = new Result();
        int first = -1, last = -1, count = 0;
        for (int i = 0; i < SpeechTap.MAX_BINS; i++) if (tap.have[i]) { if (first < 0) first = i; last = i; count++; }
        r.seconds = count * SpeechTap.BIN_MS / 1000;
        if (count == 0) { r.problem = "No audio could be measured (surround passthrough?)."; return r; }
        if (r.seconds < 90) { r.problem = "Let it play about " + (90 - r.seconds) + " more seconds so the app can listen, then try again."; return r; }
        int n = last - first + 1;
        double[] a = new double[n];
        double mean = 0; int m = 0;
        for (int i = 0; i < n; i++) if (tap.have[first + i]) { a[i] = Math.log(tap.energy[first + i] + 1e-4); mean += a[i]; m++; }
        mean /= Math.max(1, m);
        for (int i = 0; i < n; i++) if (!tap.have[first + i]) a[i] = mean;
        double[] sm = new double[n];
        for (int i = 0; i < n; i++) { double s = 0; int c = 0; for (int k = -1; k <= 1; k++) if (i + k >= 0 && i + k < n) { s += a[i + k]; c++; } sm[i] = s / c; }
        double mu = 0; for (double v : sm) mu += v; mu /= n;
        double var = 0; for (double v : sm) var += (v - mu) * (v - mu);
        double sd = Math.sqrt(var / n);
        if (sd < 1e-6) { r.problem = "The audio is too flat to line up."; return r; }
        for (int i = 0; i < n; i++) sm[i] = (sm[i] - mu) / sd;

        int range = 400; // +/- 40 s in bins
        boolean[] active = new boolean[n + 2 * range + 2];
        long originMs = (long) (first - range) * SpeechTap.BIN_MS;
        for (SrtSubtitles.Cue c : subs.cues) {
            int s = (int) Math.floor((c.start - originMs) / (double) SpeechTap.BIN_MS), e = (int) Math.ceil((c.end - originMs) / (double) SpeechTap.BIN_MS);
            for (int i = Math.max(0, s); i < Math.min(active.length, e); i++) active[i] = true;
        }
        double[] scores = new double[2 * range + 1];
        int bestIdx = -1;
        for (int d = -range; d <= range; d++) {
            double sum = 0, sumS = 0, sumSS = 0; int cnt = 0;
            for (int i = 0; i < n; i++) {
                int j = i + range - d; // subtitle bin that would be on screen at audio bin i
                double s = (j >= 0 && j < active.length && active[j]) ? 1 : 0;
                sum += sm[i] * s; sumS += s; sumSS += s; cnt++;
            }
            double meanS = sumS / cnt, varS = sumSS / cnt - meanS * meanS;
            double score = varS < 1e-9 ? -1 : (sum / cnt) / Math.sqrt(varS);
            scores[d + range] = score;
            if (bestIdx < 0 || score > scores[bestIdx]) bestIdx = d + range;
        }
        double best = scores[bestIdx], second = -1;
        for (int k = 0; k < scores.length; k++) if (Math.abs(k - bestIdx) > 15 && scores[k] > second) second = scores[k];
        r.delayMs = (long) (bestIdx - range) * SpeechTap.BIN_MS;
        r.score = best; r.runnerUp = second;
        r.confident = best > 0.12 && best > second * 1.25;
        if (!r.confident) r.problem = "Couldn't find a confident match yet. Try again after a few more minutes of dialogue.";
        return r;
    }
}
