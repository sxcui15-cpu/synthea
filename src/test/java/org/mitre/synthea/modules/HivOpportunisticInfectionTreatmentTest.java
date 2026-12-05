package org.mitre.synthea.modules;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotSame;
import static org.junit.Assert.assertTrue;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.spy;

import com.google.gson.JsonObject;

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
import org.mitre.synthea.world.concepts.HealthRecord.Code;
import org.mitre.synthea.world.concepts.HealthRecord.EncounterType;
import org.mitre.synthea.world.concepts.HealthRecord.Entry;
import org.mitre.synthea.world.concepts.HealthRecord.Medication;
import org.mitre.synthea.world.geography.Location;

public class HivOpportunisticInfectionTreatmentTest {
  private static final String PCP = "415125002";
  private static final String TOXO = "192701001";
  private static final String TMP_SMX = "198335";
  private static final String PREDNISONE = "312615";
  private static final String PYRIMETHAMINE = "198182";
  private static final String SULFADIAZINE = "198228";
  private static final String LEUCOVORIN = "197862";

  private Person person;
  private long time;

  /**
   * Prepare an adult with diagnosed HIV, low CD4 and a provider for treatment visits.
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
    person.attributes.put("hiv_cd4", 150);
    person.history = new LinkedList<>();
    Provider provider = TestHelper.buildMockProvider();
    for (EncounterType type : EncounterType.values()) {
      person.setProvider(type, provider);
    }
    PayerManager.loadPayers(new Location("Massachusetts", null));
    person.coverage.setPlanToNoInsurance((long) person.attributes.get(Person.BIRTHDATE));
    person.coverage.getLastPlanRecord().updateStopTime(time + Utilities.convertTime("years", 5));
    Map<Integer, Double> qols = new HashMap<>();
    qols.put(2019, 1.0);
    person.attributes.put(QualityOfLifeModule.QOLS, qols);
    doReturn(0.999).when(person).rand();
  }

  private void diagnose(String code, String attribute, long at) {
    Entry condition = person.record.conditionStart(at, code);
    condition.codes.add(new Code("SNOMED-CT", code, code));
    person.attributes.put(attribute, condition);
    // conditionStart opens an ad hoc wellness encounter that would block the module's encounter
    person.record.encounterEnd(at, EncounterType.WELLNESS);
    person.releaseCurrentEncounter(at, EncounterModule.NAME);
  }

  private void process(Module module, long at) {
    assertFalse(module.process(person, at));
    assertFalse(person.hasCurrentEncounter());
  }

  private Medication active(String code) {
    assertTrue(code, person.record.medicationActive(code));
    return (Medication) person.record.present.get(code);
  }

  private static int dose(Medication medication, String field) {
    JsonObject dosage = medication.prescriptionDetails.getAsJsonObject("dosage");
    return dosage.get(field).getAsInt();
  }

  private static long days(int n) {
    return Utilities.convertTime("days", n);
  }

  private static long months(int n) {
    return Utilities.convertTime("months", n);
  }

  @Test
  public void pcpIsTreatedThenGetsSecondaryProphylaxisUntilCd4Recovers() {
    Module pcp = Module.getModuleByPath("hiv_pcp_treatment");
    diagnose(PCP, "hiv_pcp", time);
    process(pcp, time);
    Medication treatment = active(TMP_SMX);
    assertEquals(2, dose(treatment, "amount"));
    assertEquals(3, dose(treatment, "frequency"));
    assertFalse(treatment.chronic);
    assertFalse(person.record.medicationActive(PREDNISONE));
    assertEquals(true, person.attributes.get("hiv_pcp_care"));

    process(pcp, time + days(20));
    assertTrue(person.record.conditionActive(PCP));
    assertEquals(0L, treatment.stop);

    long courseEnd = time + days(21);
    process(pcp, courseEnd);
    assertEquals(courseEnd, treatment.stop);
    assertFalse(person.record.conditionActive(PCP));
    Medication prophylaxis = active(TMP_SMX);
    assertNotSame(treatment, prophylaxis);
    assertTrue(prophylaxis.chronic);
    assertEquals(1, dose(prophylaxis, "amount"));
    assertEquals(1, dose(prophylaxis, "frequency"));

    person.attributes.put("hiv_cd4", 250);
    process(pcp, courseEnd + months(3) + days(7));
    assertEquals(0L, prophylaxis.stop);
    long recovered = courseEnd + months(6) + days(14);
    process(pcp, recovered);
    assertEquals(recovered, prophylaxis.stop);
    assertEquals(false, person.attributes.get("hiv_pcp_care"));

    person.attributes.put("hiv_cd4", 150);
    process(pcp, recovered + days(7));
    assertNotSame(prophylaxis, active(TMP_SMX));
    assertEquals(true, person.attributes.get("hiv_pcp_care"));
  }

  @Test
  public void cd4BelowThresholdResetsPcpRecoveryCount() {
    Module pcp = Module.getModuleByPath("hiv_pcp_treatment");
    diagnose(PCP, "hiv_pcp", time);
    process(pcp, time);
    long courseEnd = time + days(21);
    process(pcp, courseEnd);
    Medication prophylaxis = active(TMP_SMX);
    person.attributes.put("hiv_cd4", 250);
    process(pcp, courseEnd + months(3) + days(7));
    person.attributes.put("hiv_cd4", 199);
    process(pcp, courseEnd + months(6) + days(14));
    person.attributes.put("hiv_cd4", 250);
    process(pcp, courseEnd + months(9) + days(21));
    assertEquals(0L, prophylaxis.stop);
    process(pcp, courseEnd + months(12) + days(28));
    assertTrue(prophylaxis.stop > 0L);
  }

  @Test
  public void moderateToSeverePcpAddsPrednisoneForTheCourse() {
    doReturn(0.0).when(person).rand();
    Module pcp = Module.getModuleByPath("hiv_pcp_treatment");
    diagnose(PCP, "hiv_pcp", time);
    process(pcp, time);
    Medication prednisone = active(PREDNISONE);
    assertEquals(2, dose(prednisone, "amount"));
    assertEquals(2, dose(prednisone, "frequency"));
    process(pcp, time + days(21));
    assertEquals(time + days(21), prednisone.stop);
    assertFalse(person.record.medicationActive(PREDNISONE));
  }

  @Test
  public void newPcpEpisodeDuringProphylaxisRestartsTreatment() {
    Module pcp = Module.getModuleByPath("hiv_pcp_treatment");
    diagnose(PCP, "hiv_pcp", time);
    process(pcp, time);
    long courseEnd = time + days(21);
    process(pcp, courseEnd);
    Medication prophylaxis = active(TMP_SMX);
    long relapse = courseEnd + months(1);
    diagnose(PCP, "hiv_pcp", relapse);
    process(pcp, relapse);
    assertEquals(relapse, prophylaxis.stop);
    Medication treatment = active(TMP_SMX);
    assertEquals(3, dose(treatment, "frequency"));
    process(pcp, relapse + days(21));
    assertFalse(person.record.conditionActive(PCP));
    assertEquals(1, dose(active(TMP_SMX), "frequency"));
  }

  @Test
  public void toxoplasmosisIsTreatedThenGetsMaintenanceUntilCd4Recovers() {
    Module toxo = Module.getModuleByPath("hiv_toxoplasmosis_treatment");
    diagnose(TOXO, "hiv_toxoplasma_encephalitis", time);
    process(toxo, time);
    Medication pyrimethamine = active(PYRIMETHAMINE);
    Medication sulfadiazine = active(SULFADIAZINE);
    Medication leucovorin = active(LEUCOVORIN);
    assertEquals(3, dose(pyrimethamine, "amount"));
    assertEquals(4, dose(sulfadiazine, "frequency"));
    assertEquals(1, dose(leucovorin, "amount"));
    assertEquals(true, person.attributes.get("hiv_toxoplasmosis_care"));

    process(toxo, time + days(41));
    assertTrue(person.record.conditionActive(TOXO));
    long courseEnd = time + Utilities.convertTime("weeks", 6);
    process(toxo, courseEnd);
    assertFalse(person.record.conditionActive(TOXO));
    for (Medication treatment : new Medication[] {pyrimethamine, sulfadiazine, leucovorin}) {
      assertEquals(courseEnd, treatment.stop);
    }
    Medication maintenance = active(PYRIMETHAMINE);
    assertTrue(maintenance.chronic);
    assertEquals(1, dose(maintenance, "amount"));
    assertEquals(2, dose(active(SULFADIAZINE), "frequency"));
    active(LEUCOVORIN);

    person.attributes.put("hiv_cd4", 200);
    process(toxo, courseEnd + months(3) + days(7));
    person.attributes.put("hiv_cd4", 250);
    process(toxo, courseEnd + months(6) + days(14));
    process(toxo, courseEnd + months(9) + days(21));
    assertEquals(0L, maintenance.stop);
    process(toxo, courseEnd + months(12) + days(28));
    assertTrue(maintenance.stop > 0L);
    for (String code : new String[] {PYRIMETHAMINE, SULFADIAZINE, LEUCOVORIN}) {
      assertFalse(code, person.record.medicationActive(code));
    }
    assertEquals(false, person.attributes.get("hiv_toxoplasmosis_care"));
  }

  @Test
  public void primaryProphylaxisLeavesSecondaryProphylaxisAlone() {
    Module prophylaxis = Module.getModuleByPath("hiv/hiv_oi_prophylaxis");
    person.attributes.put("hiv_continuous_art", true);
    person.attributes.put("hiv_cd4", 250);
    assertEquals("Stop Meds", prophylaxis.getState("Check Path").transition(person, time));
    person.attributes.put("hiv_pcp_care", true);
    assertEquals("Terminal", prophylaxis.getState("Check Path").transition(person, time));
    person.attributes.put("hiv_pcp_care", false);
    person.attributes.put("hiv_toxoplasmosis_care", true);
    person.attributes.put("hiv_cd4", 150);
    assertEquals("Terminal", prophylaxis.getState("Check Path").transition(person, time));
  }
}
