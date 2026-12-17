package org.telegram.messenger;

import java.io.File;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

import shark.AndroidObjectInspectors;
import shark.AndroidReferenceMatchers;
import shark.HeapAnalysis;
import shark.HeapAnalysisSuccess;
import shark.HeapAnalyzer;
import shark.HeapField;
import shark.HeapObject;
import shark.Leak;
import shark.LeakingObjectFinder;
import shark.MetadataExtractor;
import shark.OnAnalysisProgressListener;

/**
 * sGram: по снимку кучи ищет, кто держит закрытые чаты (ChatActivity с sgramDead = true),
 * и возвращает цепочки ссылок от корня GC — для Crash Reports.
 */
public class SgramLeakFinder {

    private static final int MAX_OBJECTS = 60, MAX_GROUPS = 20, MAX_TEXT = 60000;

    public static String analyze(File hprof) {
        // по закрытым чатам каждого диалога по очереди: держатели у разных чатов бывают разные,
        // а первые MAX_OBJECTS подряд обычно все из одного-двух диалогов
        LeakingObjectFinder finder = graph -> {
            java.util.Map<Long, List<Long>> byDialog = new java.util.LinkedHashMap<>();
            HeapObject.HeapClass cls = graph.findClassByName("org.telegram.ui.ChatActivity");
            if (cls != null) {
                Iterator<HeapObject.HeapInstance> it = cls.getInstances().iterator();
                while (it.hasNext()) {
                    HeapObject.HeapInstance instance = it.next();
                    HeapField field = instance.get("org.telegram.ui.ChatActivity", "sgramDead");
                    Boolean dead = field != null ? field.getValue().getAsBoolean() : null;
                    if (dead == null || !dead) continue;
                    HeapField did = instance.get("org.telegram.ui.ChatActivity", "dialog_id");
                    Long dialog = did != null ? did.getValue().getAsLong() : null;
                    byDialog.computeIfAbsent(dialog != null ? dialog : 0L, k -> new ArrayList<>()).add(instance.getObjectId());
                }
            }
            Set<Long> ids = new LinkedHashSet<>();
            for (int round = 0; ids.size() < MAX_OBJECTS; round++) {
                boolean added = false;
                for (List<Long> list : byDialog.values()) {
                    if (round < list.size() && ids.size() < MAX_OBJECTS) {
                        ids.add(list.get(round));
                        added = true;
                    }
                }
                if (!added) break;
            }
            return ids;
        };
        HeapAnalysis analysis = new HeapAnalyzer(OnAnalysisProgressListener.Companion.getNO_OP()).analyze(
                hprof, finder, AndroidReferenceMatchers.Companion.getAppDefaults(), false,
                AndroidObjectInspectors.Companion.getAppDefaults(), MetadataExtractor.Companion.getNO_OP(), null);
        StringBuilder sb = new StringBuilder();
        sb.append("dump ").append(hprof.length() / 1048576).append(" MB, analysis ").append(analysis.getAnalysisDurationMillis() / 1000).append(" s\n");
        if (!(analysis instanceof HeapAnalysisSuccess)) {
            sb.append(analysis);
            return cut(sb);
        }
        HeapAnalysisSuccess success = (HeapAnalysisSuccess) analysis;
        List<Leak> leaks = new ArrayList<>();
        leaks.addAll(success.getApplicationLeaks());
        leaks.addAll(success.getLibraryLeaks());
        leaks.sort((a, b) -> b.getLeakTraces().size() - a.getLeakTraces().size());
        sb.append("holders: ").append(leaks.size()).append(", unreachable (not leaked): ").append(success.getUnreachableObjects().size()).append('\n');
        for (int i = 0; i < leaks.size() && i < MAX_GROUPS; i++) {
            Leak leak = leaks.get(i);
            sb.append("\n#").append(i + 1).append(": ").append(leak.getLeakTraces().size()).append(" chats, ").append(leak.getShortDescription()).append('\n');
            // первые четыре цепочки — подробно (имена потоков, состояние view), остальные — коротко
            sb.append(i < 4 ? leak.getLeakTraces().get(0).toString() : leak.getLeakTraces().get(0).toSimplePathString()).append('\n');
        }
        return cut(sb);
    }

    private static String cut(StringBuilder sb) {
        return sb.length() > MAX_TEXT ? sb.substring(0, MAX_TEXT) + "\n…" : sb.toString();
    }
}
