package dev.mulligan.forge;

import dev.mulligan.protocol.View;
import forge.card.CardRules;
import forge.card.ColorSet;
import forge.item.PaperCard;
import forge.model.FModel;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.TreeSet;

/** The engine's card list, for deck building: search by name and text for display. */
public final class ForgeCatalog {
    private ForgeCatalog() {}

    private static volatile List<String> names;
    private static volatile List<String> lower;

    private static void load() {
        if (names != null) return;
        TreeSet<String> sorted = new TreeSet<>(String.CASE_INSENSITIVE_ORDER);
        for (PaperCard pc : FModel.getMagicDb().getCommonCards().getUniqueCards()) sorted.add(pc.getName());
        List<String> n = new ArrayList<>(sorted);
        List<String> l = new ArrayList<>(n.size());
        for (String s : n) l.add(s.toLowerCase(Locale.ROOT));
        lower = l;
        names = n;
    }

    /** Names that start with the query first, then names that contain it. */
    public static List<String> search(String query, int limit) {
        load();
        String q = query == null ? "" : query.strip().toLowerCase(Locale.ROOT);
        List<String> out = new ArrayList<>();
        if (q.isEmpty()) return out;
        for (int i = 0; i < lower.size() && out.size() < limit; i++) if (lower.get(i).startsWith(q)) out.add(names.get(i));
        for (int i = 0; i < lower.size() && out.size() < limit; i++) {
            if (!lower.get(i).startsWith(q) && lower.get(i).contains(q)) out.add(names.get(i));
        }
        return out;
    }

    public static boolean knows(String name) {
        return name != null && FModel.getMagicDb().getCommonCards().contains(name);
    }

    /** Colour identity as letters from WUBRG; empty when colourless or when the card is not known. */
    public static String identity(String name) {
        if (name == null) return "";
        PaperCard pc = FModel.getMagicDb().getCommonCards().getCard(name);
        if (pc == null) return "";
        ColorSet cs = pc.getRules().getColorIdentity();
        StringBuilder out = new StringBuilder();
        if (cs != null) {
            if (cs.hasWhite()) out.append('W');
            if (cs.hasBlue()) out.append('U');
            if (cs.hasBlack()) out.append('B');
            if (cs.hasRed()) out.append('R');
            if (cs.hasGreen()) out.append('G');
        }
        return out.toString();
    }

    public static View.CardInfo info(String name) {
        if (name == null) return null;
        PaperCard pc = FModel.getMagicDb().getCommonCards().getCard(name);
        if (pc == null) return null;
        CardRules r = pc.getRules();
        boolean land = r.getType().isLand();
        String cost = r.getManaCost() == null || land ? "" : r.getManaCost().getSimpleString().replace("{", "").replace("}", "");
        StringBuilder colors = new StringBuilder();
        ColorSet cs = r.getColor();
        if (cs != null) {
            if (cs.hasWhite()) colors.append('W');
            if (cs.hasBlue()) colors.append('U');
            if (cs.hasBlack()) colors.append('B');
            if (cs.hasRed()) colors.append('R');
            if (cs.hasGreen()) colors.append('G');
        }
        String stats = r.getType().isCreature() ? r.getPower() + "/" + r.getToughness()
                : r.getType().isPlaneswalker() && r.getInitialLoyalty() != null ? r.getInitialLoyalty() : "";
        String text = r.getOracleText() == null ? "" : r.getOracleText().replace("\\n", "\n");
        return new View.CardInfo(pc.getName(), pc.getName(), cost, String.valueOf(r.getType()), text, stats, colors.toString(), land);
    }
}
