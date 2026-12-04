package org.mitre.synthea.modules;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.spy;

import java.io.IOException;
import java.util.HashMap;
import java.util.LinkedList;
import java.util.Map;

import org.junit.Before;
import org.junit.Test;
import org.mitre.synthea.TestHelper;
import org.mitre.synthea.engine.Module;
import org.mitre.synthea.helpers.Utilities;
import org.mitre.synthea.world.agents.PayerManager;
import org.mitre.synthea.world.agents.Person;
import org.mitre.synthea.world.agents.Provider;
import org.mitre.synthea.world.concepts.HealthRecord.EncounterType;
import org.mitre.synthea.world.concepts.HealthRecord.Entry;
import org.mitre.synthea.world.geography.Location;

public class HivAidsDefiningIllnessesTest {
  private static final String AIDS = "62479008";
  private static final String PCP = "415125002";
  private static final String TOXO = "192701001";
  private static final String MAC = "371687002";
  private static final String CANDIDIASIS = "20639004";
  private static final String KAPOSI = "109385007";

  private Person person;
  private Module illnesses;
  private long time;

  /**
   * Prepare an adult with diagnosed HIV and a provider for monitoring visits.
   * @throws IOException if payer reference data cannot be loaded
   */
  @Before
  public void setup() throws IOException {
    time = TestHelper.timestamp(2020, 1, 1, 0, 0, 0);
    person = spy(new Person(0L));
    person.attributes.put(Person.BIRTHDATE, time - Utilities.convertTime("years", 35));
    person.attributes.put(Person.GENDER, "M");
    person.attributes.put(Person.INCOME, 100000);
    person.attributes.put(Person.OCCUPATION_LEVEL, 1.0);
    person.attributes.put("hiv_infection", true);
    person.attributes.put("hiv_cd4", 49);
    person.history = new LinkedList<>();
    Provider provider = TestHelper.buildMockProvider();
    for (EncounterType type : EncounterType.values()) {
      person.setProvider(type, provider);
    }
    PayerManager.loadPayers(new Location("Massachusetts", null));
    person.coverage.setPlanToNoInsurance((long) person.attributes.get(Person.BIRTHDATE));
    person.coverage.getLastPlanRecord().updateStopTime(time + Utilities.convertTime("years", 2));
    Map<Integer, Double> qols = new HashMap<>();
    qols.put(2019, 1.0);
    person.attributes.put(QualityOfLifeModule.QOLS, qols);
    illnesses = Module.getModuleByPath("hiv/hiv_aids_defining_illnesses");
    doReturn(0.999).when(person).rand();
  }

  private String transition(String state) {
    return illnesses.getState(state).transition(person, time);
  }

  private void medication(String code) {
    person.record.medicationStart(time, code, true);
  }

  private void visit(Module visits, long at) {
    assertFalse(visits.process(person, at));
    assertFalse(person.hasCurrentEncounter());
  }

  @Test
  public void excludesMissingCd4NegativeCd4AndPeopleWithoutHiv() {
    person.attributes.remove("hiv_cd4");
    assertEquals("Terminal", transition("Initial"));
    person.attributes.put("hiv_cd4", -1);
    assertEquals("Terminal", transition("Initial"));
    person.attributes.put("hiv_cd4", 49);
    person.attributes.put("hiv_infection", false);
    assertEquals("Terminal", transition("Initial"));
    person.attributes.remove("hiv_infection");
    assertEquals("Terminal", transition("Initial"));
  }

  @Test
  public void excludesChildrenUnderSixPerCdc2014Staging() {
    person.attributes.put(Person.BIRTHDATE, TestHelper.timestamp(2014, 1, 2, 0, 0, 0));
    person.attributes.remove(Person.BIRTHDATE_AS_LOCALDATE);
    assertEquals("Terminal", transition("Initial"));
    person.attributes.put(Person.BIRTHDATE, TestHelper.timestamp(2014, 1, 1, 0, 0, 0));
    person.attributes.remove(Person.BIRTHDATE_AS_LOCALDATE);
    assertEquals("Check Candidiasis Resolution", transition("Initial"));
  }

  @Test
  public void activePcpAndToxoplasmosisAreNotDiagnosedAgain() {
    person.attributes.put("toxoplasma_positive", true);
    doReturn(0.0).when(person).rand();
    person.record.conditionStart(time, PCP);
    assertEquals("Check Toxoplasmosis Risk", transition("Check PCP Risk"));
    person.record.conditionStart(time, TOXO);
    assertEquals("Check MAC Risk", transition("Check Toxoplasmosis Risk"));
  }

  @Test
  public void cd4BoundaryForAidsIsStrictlyBelow200() throws Exception {
    Module visits = TestHelper.getFixture("hiv_aids_defining_illnesses_visits.json");
    person.attributes.put("hiv_cd4", 200);
    visit(visits, time);
    assertFalse(person.record.conditionActive(AIDS));
    person.attributes.put("hiv_cd4", 199);
    visit(visits, time + Utilities.convertTime("months", 3));
    assertTrue(person.record.conditionActive(AIDS));
    assertFalse(person.record.conditionActive(PCP));
  }

  @Test
  public void toxoplasmosisRequiresPositiveSerologyAndCd4Below100() {
    doReturn(0.0).when(person).rand();
    assertEquals("Check MAC Risk", transition("Check Toxoplasmosis Risk"));
    person.attributes.put("toxoplasma_positive", false);
    assertEquals("Check MAC Risk", transition("Check Toxoplasmosis Risk"));
    person.attributes.put("toxoplasma_positive", true);
    person.attributes.put("hiv_cd4", 100);
    assertEquals("Check MAC Risk", transition("Check Toxoplasmosis Risk"));
    person.attributes.put("hiv_cd4", 99);
    assertEquals("Toxoplasma Encephalitis", transition("Check Toxoplasmosis Risk"));
  }

  @Test
  public void macRequiresCd4Below50AndIsNotDuplicated() {
    doReturn(0.0).when(person).rand();
    person.attributes.put("hiv_cd4", 50);
    assertEquals("Check Candidiasis Risk", transition("Check MAC Risk"));
    person.attributes.put("hiv_cd4", 49);
    assertEquals("Disseminated MAC", transition("Check MAC Risk"));
    person.record.conditionStart(time, MAC);
    assertEquals("Check Candidiasis Risk", transition("Check MAC Risk"));
  }

  @Test
  public void pcpProphylaxisLowersRiskForEverySupportedDrug() {
    doReturn(0.02).when(person).rand();
    assertEquals("Pneumocystis Pneumonia", transition("Check PCP Risk"));
    for (String code : new String[] {"198335", "198334", "197558", "308429"}) {
      medication(code);
      assertEquals("Check Toxoplasmosis Risk", transition("Check PCP Risk"));
      person.record.medicationEnd(time, code, null);
    }
  }

  @Test
  public void toxoplasmosisProphylaxisLowersRisk() {
    person.attributes.put("toxoplasma_positive", true);
    doReturn(0.02).when(person).rand();
    assertEquals("Toxoplasma Encephalitis", transition("Check Toxoplasmosis Risk"));
    for (String code : new String[] {"198335", "198182", "308429"}) {
      medication(code);
      assertEquals("Check MAC Risk", transition("Check Toxoplasmosis Risk"));
      person.record.medicationEnd(time, code, null);
    }
  }

  @Test
  public void macProphylaxisLowersRisk() {
    doReturn(0.05).when(person).rand();
    assertEquals("Disseminated MAC", transition("Check MAC Risk"));
    for (String code : new String[] {"204844", "197517"}) {
      medication(code);
      assertEquals("Check Candidiasis Risk", transition("Check MAC Risk"));
      person.record.medicationEnd(time, code, null);
    }
  }

  @Test
  public void candidiasisRiskIncreasesBelow100() {
    doReturn(0.03).when(person).rand();
    person.attributes.put("hiv_cd4", 100);
    assertEquals("Check Kaposi Sarcoma Risk", transition("Check Candidiasis Risk"));
    person.attributes.put("hiv_cd4", 99);
    assertEquals("Esophageal Candidiasis", transition("Check Candidiasis Risk"));
  }

  @Test
  public void kaposiIsNotDiagnosedTwice() {
    doReturn(0.0).when(person).rand();
    assertEquals("Kaposi Sarcoma", transition("Check Kaposi Sarcoma Risk"));
    person.record.conditionStart(time, KAPOSI);
    assertEquals("Terminal", transition("Check Kaposi Sarcoma Risk"));
  }

  @Test
  public void visitsRecordAllIllnessesAndDiagnosticProcedures() throws Exception {
    person.attributes.put("toxoplasma_positive", true);
    doReturn(0.0).when(person).rand();
    Module visits = TestHelper.getFixture("hiv_aids_defining_illnesses_visits.json");
    visit(visits, time);
    for (String code : new String[] {AIDS, PCP, TOXO, MAC, CANDIDIASIS, KAPOSI}) {
      assertTrue(code, person.record.conditionActive(code));
    }
    assertEquals(6, person.record.encounters.get(0).conditions.size());
    assertEquals(4, person.record.encounters.get(0).procedures.size());
    assertTrue(person.record.encounters.get(0).medications.isEmpty());
    for (Entry procedure : person.record.encounters.get(0).procedures) {
      assertEquals("SNOMED-CT", procedure.codes.get(0).system);
    }
    assertNotNull(person.attributes.get("hiv_mac"));
  }

  @Test
  public void nextVisitResolvesCandidiasisAndLeavesTreatedIllnessesToTreatmentModules()
      throws Exception {
    person.attributes.put("toxoplasma_positive", true);
    doReturn(0.0).when(person).rand();
    Module visits = TestHelper.getFixture("hiv_aids_defining_illnesses_visits.json");
    visit(visits, time);
    Entry aids = person.record.present.get(AIDS);
    medication("198335");
    person.attributes.put("hiv_cd4", 500);
    long later = time + Utilities.convertTime("months", 3);
    visit(visits, later);
    assertFalse(person.record.conditionActive(CANDIDIASIS));
    assertEquals(later, person.record.encounters.get(0).conditions.stream()
        .filter(entry -> entry.type.equals(CANDIDIASIS)).findFirst().get().stop);
    assertEquals(aids, person.record.present.get(AIDS));
    for (String code : new String[] {PCP, TOXO, MAC, KAPOSI}) {
      assertTrue(code, person.record.conditionActive(code));
    }
    assertTrue(person.record.medicationActive("198335"));
    assertTrue(person.record.encounters.get(1).conditions.isEmpty());
  }

  @Test
  public void careCallsIllnessesAfterProphylaxis() {
    Module care = Module.getModuleByPath("hiv_care");
    assertEquals("Monitoring AIDS-Defining Illnesses",
        care.getState("Monitoring Medication").transition(person, time));
    assertNotNull(care.getState("Monitoring AIDS-Defining Illnesses"));
  }
}
