package forge.game.cost;

import forge.ai.AITest;
import forge.game.GameEntityCounterTable;
import forge.game.ability.ApiType;
import forge.game.ability.SpellApiBased;
import forge.game.card.Card;
import forge.game.card.CardCollection;
import forge.game.card.CardZoneTable;
import forge.game.card.CounterEnumType;
import forge.game.card.CounterType;
import forge.game.card.CounterCustomType;
import forge.game.card.CounterKeywordType;
import forge.game.keyword.DefaultKeywordView;
import forge.game.spellability.SpellAbility;
import forge.game.trigger.TriggerAlways;
import forge.game.zone.ZoneType;
import org.testng.annotations.DataProvider;
import org.testng.annotations.Test;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.jar.JarFile;
import java.util.stream.Stream;

import static org.testng.Assert.*;

/** An explicit semantic review inventory: unknown types or fields must fail, not default to safe. */
public class CostDefinitionCopyTest extends AITest {
    @Test
    public void copiedUntapCostRechecksSourceWhenPaid() {
        final var player = initAndCreateGame().getPlayers().get(0);
        final Card source = addCard("Forest", player);
        final SpellAbility ability = forge.game.ability.AbilityFactory.getAbility("AB$ Draw | Cost$ Q | NumCards$ 1", source);
        ability.setActivatingPlayer(player);
        final Cost original = ability.getPayCosts();
        final CostUntap first = original.copyForDefinition().getCostPartByType(CostUntap.class);
        final CostUntap second = original.copyForDefinition().getCostPartByType(CostUntap.class);
        assertNotSame(first, second);
        source.setTapped(true);
        assertTrue(second.canPay(ability, player, false));
        assertTrue(first.payAsDecided(player, PaymentDecision.number(1), ability, false));
        assertFalse(source.isTapped());
        assertFalse(second.payAsDecided(player, PaymentDecision.number(1), ability, false));
        source.setTapped(true);
        assertTrue(second.payAsDecided(player, PaymentDecision.number(1), ability, false));
        assertFalse(source.isTapped());
    }

    @Test
    public void copiedStoredRollCostUsesThePayingCardsResults() {
        final var player = initAndCreateGame().getPlayers().get(0);
        final Card source = addCard("Forest", player);
        final Card other = addCard("Island", player);
        final String text = "AB$ Draw | Cost$ RemoveStoredRoll<Remove/6/Result/1/4> | NumCards$ 1";
        final SpellAbility ability = forge.game.ability.AbilityFactory.getAbility(text, source);
        final SpellAbility second = forge.game.ability.AbilityFactory.getAbility(text, other);
        ability.setActivatingPlayer(player);
        second.setActivatingPlayer(player);
        final Cost original = ability.getPayCosts();
        final CostRemoveStoredRoll copy = original.copyForDefinition().getCostPartByType(CostRemoveStoredRoll.class);
        source.addStoredRolls(List.of(4));
        other.addStoredRolls(List.of(3));
        assertTrue(copy.canPay(ability, player, false));
        assertFalse(copy.canPay(second, player, false));
        assertTrue(copy.payAsDecided(player, PaymentDecision.number(4), ability, false));
        assertEquals(ability.getSVar("Result"), "4");
        assertFalse(original.getCostPartByType(CostRemoveStoredRoll.class).canPay(ability, player, false));
        assertEquals(other.getStoredRolls(), List.of(3));
        other.replaceStoredRoll(List.of(4));
        assertTrue(copy.canPay(second, player, false));
    }

    private static final Map<String, String> SCRIPTS = new LinkedHashMap<>();
    static {
        SCRIPTS.put("CostAddMana", "AddMana<2/R>");
        SCRIPTS.put("CostBehold", "Behold<1/Creature/creature>");
        SCRIPTS.put("CostBeholdExile", "BeholdExile<1/Creature/creature>");
        SCRIPTS.put("CostBlight", "Blight<1>");
        SCRIPTS.put("CostChooseColor", "ChooseColor<1>");
        SCRIPTS.put("CostChooseCreatureType", "ChooseCreatureType<1>");
        SCRIPTS.put("CostCollectEvidence", "CollectEvidence<3>");
        SCRIPTS.put("CostDamage", "DamageYou<2>");
        SCRIPTS.put("CostDiscard", "Discard<1/Card/card>");
        SCRIPTS.put("CostDraw", "Draw<1/You>");
        SCRIPTS.put("CostEnlist", "Enlist<1/Creature/creature>");
        SCRIPTS.put("CostExert", "Exert<1/Creature/creature>");
        SCRIPTS.put("CostExile", "ExileFromGrave<1/Creature/creature/ExileTag=Donor>");
        SCRIPTS.put("CostExiledMoveToGrave", "ExiledMoveToGrave<1/Card/card>");
        SCRIPTS.put("CostExileFromStack", "ExileFromStack<1/Card/card>");
        SCRIPTS.put("CostFlipCoin", "FlipCoin<1>");
        SCRIPTS.put("CostForage", "Forage");
        SCRIPTS.put("CostGainControl", "GainControl<1/Creature/creature>");
        SCRIPTS.put("CostGainLife", "GainLife<2/Opponent/2>");
        SCRIPTS.put("CostMill", "Mill<2>");
        SCRIPTS.put("CostOr", "Or(Discard<1/Card>~PayLife<2>)");
        SCRIPTS.put("CostPartMana", "Mana<X B\\NumTimes>");
        SCRIPTS.put("CostPayEnergy", "PayEnergy<2>");
        SCRIPTS.put("CostPayLife", "PayLife<2>");
        SCRIPTS.put("CostPayShards", "PayShards<2>");
        SCRIPTS.put("CostPromiseGift", "PromiseGift");
        SCRIPTS.put("CostPutCardToLib", "PutCardToLibFromGrave<1/0/Creature/creature>");
        SCRIPTS.put("CostPutCounter", "AddCounter<1/P1P1/Creature/creature>");
        SCRIPTS.put("CostPutCounterYou", "AddCounterYou<1/ENERGY>");
        SCRIPTS.put("CostRemoveAnyCounter", "RemoveAnyCounter<X1+/P1P1/Creature/creature>");
        SCRIPTS.put("CostRemoveCounter", "SubCounterSameKind<X1+/P1P1/Creature/creature/Battlefield>");
        SCRIPTS.put("CostReturn", "Return<1/Creature/creature>");
        SCRIPTS.put("CostReveal", "RevealOrChoose<1/Creature/creature>");
        SCRIPTS.put("CostRevealChosen", "RevealChosen<Creature/creature>");
        SCRIPTS.put("CostRemoveStoredRoll", "RemoveStoredRoll<Remove/6/Result/1/4>");
        SCRIPTS.put("CostRollDice", "RollDice<1/6/Result/die>");
        SCRIPTS.put("CostSacrifice", "Sac<1/Creature/creature>");
        SCRIPTS.put("CostScry", "Scry<1>");
        SCRIPTS.put("CostTap", "T");
        SCRIPTS.put("CostTapType", "tapXType<1/Creature/creature>");
        SCRIPTS.put("CostTeamwork", "Teamwork<3>");
        SCRIPTS.put("CostTorment", "Torment");
        SCRIPTS.put("CostTraverse", "Traverse");
        SCRIPTS.put("CostUnattach", "Unattach<1/Equipment/equipment>");
        SCRIPTS.put("CostUntap", "Q");
        SCRIPTS.put("CostUntapType", "untapYType<1/Creature/creature>");
        SCRIPTS.put("CostWaterbend", "Waterbend<3>");
    }

    private static Map<String, String[]> reviewedFields() throws Exception {
        final Map<String, String[]> result = new HashMap<>();
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(
                CostDefinitionCopyTest.class.getResourceAsStream("definition-fields.tsv"), StandardCharsets.UTF_8))) {
            for (String line; (line = reader.readLine()) != null;) {
                if (line.startsWith("#") || line.isBlank()) {
                    continue;
                }
                final String[] columns = line.split("\t");
                assertEquals(columns.length, 5, "Reviewed field format: " + line);
                assertNull(result.put(columns[0], columns), "Duplicate field review: " + columns[0]);
            }
        }
        return result;
    }

    private static Set<Class<?>> discoveredTypes() throws Exception {
        final Set<String> names = new TreeSet<>();
        final Path location = Path.of(CostPart.class.getProtectionDomain().getCodeSource().getLocation().toURI());
        if (Files.isDirectory(location)) {
            try (Stream<Path> paths = Files.walk(location)) {
                paths.map(p -> location.relativize(p).toString().replace('\\', '/')).filter(n -> n.endsWith(".class"))
                        .forEach(names::add);
            }
        } else {
            try (JarFile jar = new JarFile(location.toFile())) {
                jar.stream().map(e -> e.getName()).filter(n -> n.startsWith("forge/") && n.endsWith(".class"))
                        .forEach(names::add);
            }
        }
        final Set<Class<?>> result = new HashSet<>();
        for (final String name : names) {
            if (name.endsWith("module-info.class") || name.endsWith("package-info.class")) {
                continue;
            }
            final Class<?> type = Class.forName(name.substring(0, name.length() - 6).replace('/', '.'), false,
                    CostPart.class.getClassLoader());
            if (CostPart.class.isAssignableFrom(type) || type == Cost.class) {
                result.add(type);
            }
        }
        assertFalse(result.isEmpty(), "CostPart discovery must not silently produce an empty inventory");
        return result;
    }

    @Test
    public void everyTypeAndFieldRequiresAnExplicitSemanticReview() throws Exception {
        final Set<String> concrete = new TreeSet<>();
        final Set<String> abstractTypes = new TreeSet<>();
        final Map<String, String[]> reviewed = reviewedFields();
        final Set<String> seenFields = new HashSet<>();
        for (final Class<?> type : discoveredTypes()) {
            if (type != Cost.class) {
                (Modifier.isAbstract(type.getModifiers()) ? abstractTypes : concrete).add(type.getName());
            }
            for (final Field field : type.getDeclaredFields()) {
                if (Modifier.isStatic(field.getModifiers()) || field.isSynthetic()) {
                    continue;
                }
                final String key = type.getSimpleName() + "." + field.getName();
                final String[] review = reviewed.get(key);
                assertNotNull(review, "Unreviewed field " + key + ": classify definition/runtime and verify copyForDefinition ownership");
                assertEquals(field.getGenericType().getTypeName(), review[1], "Field type changed: " + key);
                assertEquals(Modifier.isFinal(field.getModifiers()), Boolean.parseBoolean(review[2]), "Final contract changed: " + key);
                assertEquals(Modifier.isTransient(field.getModifiers()), Boolean.parseBoolean(review[3]), "Transient contract changed: " + key);
                assertTrue(Set.of("definition", "runtime", "derived").contains(review[4]), "Missing semantic role: " + key);
                seenFields.add(key);
            }
        }
        final Set<String> supported = new TreeSet<>();
        SCRIPTS.keySet().forEach(n -> supported.add("forge.game.cost." + n));
        final Set<String> unreviewedTypes = new TreeSet<>(concrete), missingTypes = new TreeSet<>(supported);
        unreviewedTypes.removeAll(supported);
        missingTypes.removeAll(concrete);
        assertTrue(unreviewedTypes.isEmpty() && missingTypes.isEmpty(), "Unreviewed concrete CostPart classes: "
                + unreviewedTypes + "; missing reviewed classes: " + missingTypes
                + ". Add a semantically verified fixture, not just an inventory entry.");
        assertEquals(abstractTypes, new TreeSet<>(Set.of("forge.game.cost.CostPart", "forge.game.cost.CostPartWithList",
                "forge.game.cost.CostPartWithTrigger")), "Review intermediate CostPart types: " + abstractTypes);
        assertEquals(seenFields, reviewed.keySet(), "Stale field reviews must be reconciled with actual source semantics");
    }

    @DataProvider
    public Object[][] definitions() {
        return SCRIPTS.entrySet().stream().map(e -> new Object[] {e.getKey(), e.getValue()}).toArray(Object[][]::new);
    }

    private static List<Field> fields(final Class<?> type) {
        final List<Field> result = new ArrayList<>();
        for (Class<?> current = type; current != Object.class; current = current.getSuperclass()) {
            for (final Field field : current.getDeclaredFields()) {
                if (!Modifier.isStatic(field.getModifiers()) && !field.isSynthetic()) {
                    field.setAccessible(true);
                    result.add(field);
                }
            }
        }
        return result;
    }

    private static void dirtyRuntime(final CostPart part) throws Exception {
        final Card marker = new Card(12345, null);
        final SpellAbility triggerAbility = new SpellApiBased(ApiType.Draw, marker, new Cost("0", false), null, Map.of("NumCards", "1"));
        for (final Field field : fields(part.getClass())) {
            final String name = field.getName();
            final Object value = field.get(part);
            if (value instanceof Cost cost) {
                for (final CostPart nested : cost.getCostParts()) {
                    dirtyRuntime(nested);
                }
            } else if (value instanceof CardCollection cards) {
                cards.add(marker);
            } else if (value instanceof CardZoneTable table) {
                table.setLastStateBattlefield(new CardCollection(marker));
                table.setLastStateGraveyard(new CardCollection(marker));
            } else if (value instanceof GameEntityCounterTable table) {
                table.put(null, marker, CounterEnumType.P1P1, 3);
                table.markRedirectedCounters();
            } else if (name.equals("discardedBefore")) {
                field.set(part, new ArrayList<>(List.of(marker)));
            } else if (name.equals("payingTrigSA")) {
                field.set(part, triggerAbility);
            } else if (name.equals("payTrig")) {
                field.set(part, new TriggerAlways(Map.of("Mode", "Always"), marker, true));
            } else if (name.equals("paidParts")) {
                field.set(part, new ArrayList<>(List.of(new CostDiscard("1", "Card", null))));
            } else if (name.equals("paidAmount")) {
                field.setInt(part, 7);
            } else if (field.getDeclaringClass() == CostPart.class
                    && (name.equals("amount") || name.equals("type") || name.equals("typeDescription"))) {
                field.set(part, "current-" + name);
            }
        }
    }

    private static void assertDefinition(final Cost source, final Cost copy) throws Exception {
        assertNotSame(copy, source);
        assertEquals(copy.isAbility(), source.isAbility());
        assertEquals(copy.isMandatory(), source.isMandatory());
        assertEquals(copy.getCostParts().size(), source.getCostParts().size());
        for (int i = 0; i < source.getCostParts().size(); i++) {
            assertPart(source.getCostParts().get(i), copy.getCostParts().get(i));
        }
    }

    private static void assertPart(final CostPart source, final CostPart copy) throws Exception {
        assertNotSame(copy, source);
        assertEquals(copy.getClass(), source.getClass(), "Concrete subtype lost");
        final Map<String, String[]> reviewed = reviewedFields();
        for (final Field field : fields(source.getClass())) {
            final String key = field.getDeclaringClass().getSimpleName() + "." + field.getName();
            final String[] review = reviewed.get(key);
            assertNotNull(review, "Unreviewed field " + key);
            final Object before = field.get(source), after = field.get(copy);
            if (review[4].equals("runtime")) {
                if (after instanceof CardCollection cards) {
                    assertNotSame(after, before, key); assertTrue(cards.isEmpty(), key + " retained payment cards");
                } else if (after instanceof CardZoneTable table) {
                    assertNotSame(after, before, key);
                    assertTrue(table.isEmpty(), key); assertTrue(table.getLastStateBattlefield().isEmpty(), key);
                    assertTrue(table.getLastStateGraveyard().isEmpty(), key);
                } else if (after instanceof GameEntityCounterTable table) {
                    assertNotSame(after, before, key); assertTrue(table.isEmpty(), key);
                    assertNull(table.getLastResult(), key);
                } else if (field.getType() == int.class) {
                    assertEquals(after, 0, key + " retained previous refund amount");
                } else {
                    assertNull(after, key + " retained execution context");
                }
            } else if (before instanceof Cost cost) {
                assertDefinition(cost, (Cost) after);
            } else {
                if (List.class.isAssignableFrom(field.getType())) {
                    assertEquals(field.getGenericType().getTypeName(), "java.util.List<forge.game.zone.ZoneType>",
                            "Unreviewed mutable definition elements: " + key);
                    assertEquals(after, before, "Definition metadata lost: " + key);
                    if (before != null) {
                        assertNotSame(after, before, "Mutable definition collection shared: " + key);
                    }
                } else {
                    assertTrue(field.getType().isPrimitive() || field.getType() == String.class
                            || field.getType() == Boolean.class || field.getType() == forge.card.mana.ManaCost.class
                            || field.getType() == CounterType.class || field.getType() == ZoneType.class,
                            "Unreviewed definition value type: " + key + " -> " + field.getType().getName());
                    if (before instanceof CounterType counter) {
                        assertTrue(counter instanceof CounterEnumType || counter instanceof CounterCustomType
                                || counter instanceof CounterKeywordType,
                                "Unreviewed CounterType value in " + key + ": " + counter.getClass().getName());
                        if (counter instanceof CounterCustomType custom) {
                            assertImmutableRecord(custom, key);
                        } else if (counter instanceof CounterKeywordType keyword) {
                            assertTrue(keyword.keyword() instanceof DefaultKeywordView, "Unreviewed KeywordView in " + key);
                            assertImmutableRecord(keyword.keyword(), key);
                        }
                    }
                    assertEquals(after, before, "Definition metadata lost: " + key);
                }
            }
        }
    }

    private static void assertImmutableRecord(final Object value, final String field) {
        assertTrue(value.getClass().isRecord(), "Expected reviewed value record in " + field);
        for (final java.lang.reflect.RecordComponent component : value.getClass().getRecordComponents()) {
            assertTrue(component.getType() == String.class || component.getType().isEnum(),
                    "Unreviewed value component " + value.getClass().getName() + "." + component.getName() + " in " + field);
        }
    }

    @Test(dataProvider = "definitions")
    public void definitionCopyPreservesMetadataAndDropsDirtyPaymentState(final String type, final String script) throws Exception {
        final Cost source = new Cost(script, false, false);
        assertEquals(source.getCostParts().size(), 1, "Fixture must represent exactly one reviewed type: " + type);
        final CostPart part = source.getCostParts().get(0);
        assertEquals(part.getClass().getSimpleName(), type, "Wrong fixture for reviewed type");
        source.setMandatory(true);
        if (part instanceof CostPartMana mana) {
            mana.setMaxWaterbend("4");
        }
        dirtyRuntime(part);
        final Cost first = source.copyForDefinition(), second = source.copyForDefinition();
        assertDefinition(source, first);
        assertDefinition(source, second);
        assertDefinition(first, first.copyForDefinition());
        for (final Field field : fields(part.getClass())) {
            final Object one = field.get(first.getCostParts().get(0)), two = field.get(second.getCostParts().get(0));
            if (one instanceof List<?> || one instanceof CardZoneTable || one instanceof GameEntityCounterTable || one instanceof Cost) {
                assertNotSame(one, two, "Independent copies share " + field);
            }
        }
        if (part instanceof CostPartWithList list) {
            assertFalse(list.getCardList().isEmpty(), "Copying must not clean the source's active payment");
            assertSame(list.getCardList(), ((CostPartWithList) part.copy()).getCardList(), "Legacy copy must retain its existing buffer semantics");
        }
    }

    @Test
    public void orderFlagsAndTapCacheAreDerivedFromTheCopiedDefinition() throws Exception {
        final Cost source = new Cost("T 2 U Discard<1/Card> PayLife<2>", true);
        source.setMandatory(true);
        Collections.reverse(source.getCostParts());
        assertDefinition(source, source.copyForDefinition());
        source.getCostParts().removeIf(CostTap.class::isInstance);
        assertTrue(source.hasTapCost(), "Fixture keeps the old cache until reconstruction");
        assertFalse(source.copyForDefinition().hasTapCost(), "Fresh cache must reflect actual copied components");
    }

    @DataProvider
    public Object[][] manaRestrictions() {
        return new Object[][] {{"Mana<X B\\XMin2>"}, {"Mana<2 U\\Exiled>"},
                {"Mana<2 U\\EnchantedCost>"}, {"Mana<2 U\\NumTimes>"}, {"XMin3 X C S W/U B/P"}, {"Waterbend<5>"}};
    }

    @Test(dataProvider = "manaRestrictions")
    public void allManaMetadataSurvivesDefinitionCopy(final String script) throws Exception {
        final Cost source = new Cost(script, false);
        source.getCostMana().setMaxWaterbend("8");
        assertDefinition(source, source.copyForDefinition());
    }

    @Test
    public void mutatedDefinitionCollectionsDoNotAffectOtherCopies() {
        final Cost source = new Cost("ExileFromGrave<1/Card> Reveal<1/Card> SubCounter<1/P1P1>", false);
        final Cost first = source.copyForDefinition(), second = source.copyForDefinition();
        first.getCostPartByType(CostExile.class).from.add(ZoneType.Library);
        first.getCostPartByType(CostReveal.class).getRevealFrom().add(ZoneType.Exile);
        first.getCostPartByType(CostRemoveCounter.class).zone.add(ZoneType.Graveyard);
        for (final Cost unaffected : List.of(source, second)) {
            assertFalse(unaffected.getCostPartByType(CostExile.class).from.contains(ZoneType.Library));
            assertFalse(unaffected.getCostPartByType(CostReveal.class).getRevealFrom().contains(ZoneType.Exile));
            assertFalse(unaffected.getCostPartByType(CostRemoveCounter.class).zone.contains(ZoneType.Graveyard));
        }
    }

    private static final class UnreviewedDiscard extends CostDiscard {
        private UnreviewedDiscard() {
            super("1", "Card", null);
        }
    }

    @Test(expectedExceptions = IllegalStateException.class, expectedExceptionsMessageRegExp = ".*UnreviewedDiscard")
    public void inheritedFactoryMustNotSilentlyLoseANewConcreteSubtype() {
        new UnreviewedDiscard().copyForDefinition();
    }

    @DataProvider
    public Object[][] counterDefinitions() {
        return new Object[][] {{"P1P1"}, {"CustomCounter"}, {"Flying"}, {"Hexproof:red"}};
    }

    @Test(dataProvider = "counterDefinitions")
    public void nativeCounterValueDefinitionsSurviveCopy(final String counter) throws Exception {
        final Cost source = new Cost("AddCounter<1/" + counter + "/Creature> AddCounterYou<1/" + counter
                + "> SubCounter<1/" + counter + "> RemoveAnyCounter<1/" + counter + "/Creature>", false);
        assertDefinition(source, source.copyForDefinition());
    }
}
