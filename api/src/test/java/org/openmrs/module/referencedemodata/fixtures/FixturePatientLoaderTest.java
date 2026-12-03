/**
 * This Source Code Form is subject to the terms of the Mozilla Public License,
 * v. 2.0. If a copy of the MPL was not distributed with this file, You can
 * obtain one at http://mozilla.org/MPL/2.0/. OpenMRS is also distributed under
 * the terms of the Healthcare Disclaimer located at http://openmrs.org/license.
 *
 * Copyright (C) OpenMRS Inc. OpenMRS is a registered trademark and the OpenMRS
 * graphic logo is a trademark of OpenMRS Inc.
 */
package org.openmrs.module.referencedemodata.fixtures;

import static org.hamcrest.CoreMatchers.containsString;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.greaterThan;
import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.is;
import static org.hamcrest.Matchers.notNullValue;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;
import static org.mockito.Matchers.any;
import static org.mockito.Matchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.time.LocalDate;
import java.time.Period;
import java.time.ZoneId;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Collectors;

import org.hibernate.cfg.Environment;
import org.junit.Before;
import org.junit.Test;
import org.openmrs.Concept;
import org.openmrs.Condition;
import org.openmrs.DrugOrder;
import org.openmrs.Encounter;
import org.openmrs.Patient;
import org.openmrs.PatientIdentifierType;
import org.openmrs.Visit;
import org.openmrs.api.APIException;
import org.openmrs.api.ConceptService;
import org.openmrs.api.PatientService;
import org.openmrs.api.context.Context;
import org.openmrs.module.idgen.service.IdentifierSourceService;
import org.openmrs.module.referencedemodata.DemoDataConceptCache;
import org.openmrs.test.BaseModuleContextSensitiveTest;
import org.openmrs.test.SkipBaseSetup;
import org.openmrs.module.referencedemodata.condition.DemoConditionGenerator;
import org.openmrs.module.referencedemodata.obs.DemoObsGenerator;
import org.openmrs.module.referencedemodata.orders.DemoOrderGenerator;
import org.openmrs.module.referencedemodata.orders.DrugOrderDescriptor;
import org.openmrs.module.referencedemodata.patient.DemoPatientGenerator;
import org.openmrs.module.referencedemodata.providers.DemoProviderGenerator;
import org.springframework.test.context.transaction.TestTransaction;
import org.springframework.transaction.UnexpectedRollbackException;

/**
 * End-to-end test for {@link FixturePatientLoader}. Runs against an in-memory H2 context,
 * seeds CIEL concepts, drugs and providers from test data XML, then loads {@code fixtures/devan-modi.json}
 * and asserts the resulting patient / encounters / orders.
 */
@SkipBaseSetup
public class FixturePatientLoaderTest extends BaseModuleContextSensitiveTest {
	
	private static final String DEVAN_PATIENT_UUID = "a1b2c3d4-e5f6-4789-a012-34567890abcd";
	
	private FixturePatientLoader loader;
	
	private IdentifierSourceService mockIss;
	
	@Override
	public Properties getRuntimeProperties() {
		Properties props = super.getRuntimeProperties();
		String url = props.getProperty(Environment.URL);
		if (url != null && url.contains("jdbc:h2:") && !url.toUpperCase().contains(";MVCC=TRUE")) {
			props.setProperty(Environment.URL, url + ";MVCC=true");
		}
		return props;
	}
	
	@Before
	public void setUp() throws Exception {
		executeDataSet(INITIAL_XML_DATASET_PACKAGE_PATH);
		executeDataSet("FixturePatientLoaderTestDataset.xml");
		executeDataSet("devanModiSeedTestDataset.xml");
		getConnection().commit();
		updateSearchIndex();
		authenticate();
		
		mockIss = mock(IdentifierSourceService.class);
		AtomicInteger counter = new AtomicInteger(100000);
		when(mockIss.generateIdentifier(any(PatientIdentifierType.class), eq("DemoData")))
				.thenAnswer(inv -> "DEMO-" + counter.getAndIncrement());
		
		loader = new FixturePatientLoader(new DemoDataConceptCache(), mockIss);
	}
	
	// ------------------------------------------------------------------------
	// tests
	// ------------------------------------------------------------------------
	
	@Test
	public void loadFixture_createsDevanModiWithExpectedDemographics() {
		Patient patient = loader.loadFixture("fixtures/devan-modi.json");
		
		assertThat(patient, notNullValue());
		assertThat(patient.getUuid(), equalTo(DEVAN_PATIENT_UUID));
		assertThat(patient.getGivenName(), equalTo("Devan"));
		assertThat(patient.getFamilyName(), equalTo("Modi"));
		assertThat(patient.getGender(), equalTo("M"));
		
		LocalDate birth = patient.getBirthdate().toInstant().atZone(ZoneId.systemDefault()).toLocalDate();
		int age = Period.between(birth, LocalDate.now()).getYears();
		assertThat("Age should be 65 relative to today", age, equalTo(65));
	}
	
	@Test
	public void loadFixture_createsThreeActiveConditions() {
		Patient patient = loader.loadFixture("fixtures/devan-modi.json");
		
		List<Condition> active = Context.getConditionService().getActiveConditions(patient);
		
		// The `conditions[]` section creates exactly 3 conditions (DM, HTN, PUD). Encounter
		// diagnoses do not create a backing Condition, so these are the only active conditions.
		java.util.Set<String> conceptUuids = active.stream()
				.map(c -> c.getCondition().getCoded())
				.filter(java.util.Objects::nonNull)
				.map(Concept::getUuid)
				.collect(java.util.stream.Collectors.toSet());
		
		String dmUuid = Context.getConceptService().getConceptByMapping("142473", "CIEL").getUuid();
		String htnUuid = Context.getConceptService().getConceptByMapping("117399", "CIEL").getUuid();
		String pudUuid = Context.getConceptService().getConceptByMapping("114262", "CIEL").getUuid();
		
		assertTrue("Active conditions should include Type 2 Diabetes Mellitus", conceptUuids.contains(dmUuid));
		assertTrue("Active conditions should include Hypertension", conceptUuids.contains(htnUuid));
		assertTrue("Active conditions should include Peptic Ulcer Disease", conceptUuids.contains(pudUuid));
		assertThat("Expected exactly 3 active conditions", active.size(), equalTo(3));
	}
	
	@Test
	public void loadFixture_createsVitalsAndBmiEncounters() {
		Patient patient = loader.loadFixture("fixtures/devan-modi.json");
		
		List<Encounter> all = Context.getEncounterService().getEncountersByPatient(patient);
		
		long encountersWithVitals = all.stream().filter(e ->
				e.getAllObs().stream().anyMatch(o ->
						"5085AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA".equals(o.getConcept().getUuid()))).count();
		assertThat("Expected 4 encounters with vitals obs (V1/V2/V3 Visit Notes + V4 Admission)",
				encountersWithVitals, equalTo(4L));
		
		long encountersWithBmi = all.stream().filter(e ->
				e.getAllObs().stream().anyMatch(o ->
						"5089AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA".equals(o.getConcept().getUuid()))).count();
		assertThat("Expected 3 encounters with BMI obs (V1, V2 Visit Notes + V5 Vitals)",
				encountersWithBmi, equalTo(3L));
	}
	
	@Test
	public void loadFixture_createsNineDrugOrders() {
		Patient patient = loader.loadFixture("fixtures/devan-modi.json");
		
		List<DrugOrder> drugOrders = Context.getOrderService().getAllOrdersByPatient(patient).stream()
				.filter(o -> o instanceof DrugOrder)
				.map(o -> (DrugOrder) o)
				.collect(Collectors.toList());
		
		assertThat("Expected 9 total drug orders", drugOrders, hasSize(9));
		
		long active = drugOrders.stream().filter(o -> o.getAutoExpireDate() == null).count();
		long inactive = drugOrders.stream().filter(o -> o.getAutoExpireDate() != null).count();
		assertThat("Expected 4 active (no autoExpire) — discharge meds", active, equalTo(4L));
		assertThat("Expected 5 inactive (autoExpire set) — initial metformin/amlodipine + 3 H. pylori",
				inactive, equalTo(5L));
	}
	
	@Test
	public void loadFixture_usesDrugRowNamedByUuidWithOneTabletDose() {
		Patient patient = loader.loadFixture("fixtures/devan-modi.json");
		
		List<DrugOrder> drugOrders = Context.getOrderService().getAllOrdersByPatient(patient).stream()
				.filter(o -> o instanceof DrugOrder)
				.map(o -> (DrugOrder) o)
				.collect(Collectors.toList());
		
		Set<String> drugNames = drugOrders.stream().map(o -> o.getDrug().getName()).collect(Collectors.toSet());
		// "Metformin 1000mg" is not the first Drug row for its concept, so it proves the drugUuid lookup.
		assertThat(drugNames, equalTo(new HashSet<>(Arrays.asList("Metformin", "Metformin 1000mg", "Amlodipine 5mg",
				"Bismuth subsalicylate 300mg", "Tetracycline 500mg", "Metronidazole 250mg", "Esomeprazole 20mg",
				"Hydrochlorothiazide 50mg"))));
		
		Concept tablet = Context.getConceptService().getConceptByMapping("1513", "CIEL");
		for (DrugOrder order : drugOrders) {
			assertThat("Dose of " + order.getDrug().getName(), order.getDose(), equalTo(1.0));
			assertThat("Dose units of " + order.getDrug().getName(), order.getDoseUnits(), equalTo(tablet));
		}
	}
	
	@Test
	public void loadFixture_createsLabObsOnFiveDates() {
		Patient patient = loader.loadFixture("fixtures/devan-modi.json");
		
		// Lab CIEL codes from the spec doc's labs table.
		Set<String> labCielCodes = new HashSet<>(Arrays.asList(
				"21", "678", "729", "1006", "857", "790", "1133", "887", "159644"));
		ConceptService cs = Context.getConceptService();
		Set<Integer> labConceptIds = labCielCodes.stream()
				.map(code -> cs.getConceptByMapping(code, "CIEL"))
				.filter(c -> c != null)
				.map(Concept::getConceptId)
				.collect(Collectors.toSet());
		
		Set<LocalDate> labDates = Context.getEncounterService().getEncountersByPatient(patient).stream()
				.flatMap(e -> e.getAllObs().stream())
				.filter(o -> labConceptIds.contains(o.getConcept().getConceptId()))
				.map(o -> o.getObsDatetime().toInstant().atZone(ZoneId.systemDefault()).toLocalDate())
				.collect(Collectors.toSet());
		assertThat("Expected 5 distinct lab dates (5y, 3y, 30d, 29d, 28d)",
				labDates, hasSize(5));
	}
	
	@Test
	public void loadFixture_createsNarrativeAndProcedureAndDischargeEncounters() {
		Patient patient = loader.loadFixture("fixtures/devan-modi.json");
		
		Set<String> typeNames = Context.getEncounterService().getEncountersByPatient(patient).stream()
				.map(e -> e.getEncounterType().getName())
				.collect(Collectors.toSet());
		assertThat("Expected Visit Note encounter type", typeNames, hasItem("Visit Note"));
		assertThat("Expected Procedure Note encounter type", typeNames, hasItem("Procedure Note"));
		assertThat("Expected Discharge Summary encounter type", typeNames, hasItem("Discharge Summary"));
		assertThat("Expected Admission encounter type", typeNames, hasItem("Admission"));
		assertThat("Expected Vitals encounter type", typeNames, hasItem("Vitals"));
		
		Concept questionConcept = Context.getConceptService().getConceptByMapping("162169", "CIEL");
		assertNotNull("CIEL:162169 concept should be pre-seeded", questionConcept);
		long textObsCount = Context.getEncounterService().getEncountersByPatient(patient).stream()
				.flatMap(e -> e.getAllObs().stream())
				.filter(o -> questionConcept.equals(o.getConcept()) && o.getValueText() != null)
				.count();
		assertThat("Expected 5 text obs (3 visit notes + 1 procedure + 1 discharge)",
				textObsCount, equalTo(5L));
	}
	
	@Test
	public void loadFixture_isIdempotentOnReload() {
		Patient first = loader.loadFixture("fixtures/devan-modi.json");
		int encountersBefore = Context.getEncounterService().getEncountersByPatient(first).size();
		int ordersBefore = Context.getOrderService().getAllOrdersByPatient(first).size();
		
		Patient second = loader.loadFixture("fixtures/devan-modi.json");
		
		assertThat("Reload should return the same patient row", second.getPatientId(), equalTo(first.getPatientId()));
		
		PatientService ps = Context.getPatientService();
		long count = ps.getAllPatients().stream()
				.filter(p -> DEVAN_PATIENT_UUID.equals(p.getUuid()))
				.count();
		assertThat("Expected exactly one patient row with Devan's UUID", count, equalTo(1L));
		
		int encountersAfter = Context.getEncounterService().getEncountersByPatient(second).size();
		int ordersAfter = Context.getOrderService().getAllOrdersByPatient(second).size();
		assertThat("Reload must not duplicate encounters", encountersAfter, equalTo(encountersBefore));
		assertThat("Reload must not duplicate orders", ordersAfter, equalTo(ordersBefore));
	}
	
	@Test
	public void loadFixture_throwsAPIExceptionWhenRequiredConceptMissing() {
		try {
			loader.loadFixture("fixtures/test-missing-concept.json");
			fail("Expected APIException for unresolvable CIEL:99999999");
		}
		catch (APIException e) {
			assertThat(e.getMessage(), containsString("99999999"));
		}
		
		// No partial patient should have been saved.
		assertNull("No patient row should be saved on concept-resolution failure",
				Context.getPatientService().getPatientByUuid("00000000-1111-2222-3333-444444444444"));
	}
	
	@Test
	public void loadFixture_assignsVisitToEachEncounter() {
		Patient devan = loader.loadFixture("fixtures/devan-modi.json");
		List<Visit> visits = Context.getVisitService().getVisitsByPatient(devan);
		assertThat(visits, hasSize(greaterThan(0)));
		for (Visit v : visits) {
			for (Encounter e : v.getEncounters()) {
				assertNotNull("Encounter " + e.getUuid() + " missing visit", e.getVisit());
				assertThat(e.getVisit().getUuid(), equalTo(v.getUuid()));
			}
		}
	}
	
	@Test
	public void loadFixture_buildsCorrectNumberOfVisits() {
		Patient devan = loader.loadFixture("fixtures/devan-modi.json");
		assertThat(Context.getVisitService().getVisitsByPatient(devan), hasSize(5));
	}
	
	@Test
	public void loadFixture_groupsHospitalizationEncountersInOneVisit() {
		Patient devan = loader.loadFixture("fixtures/devan-modi.json");
		Visit hospitalization = Context.getVisitService().getVisitsByPatient(devan).stream()
				.filter(v -> "Facility Visit".equalsIgnoreCase(v.getVisitType().getName()))
				.findFirst().orElseThrow(() -> new AssertionError("No Facility Visit (hospitalization) visit"));
		
		Set<String> typeNames = hospitalization.getEncounters().stream()
				.map(e -> e.getEncounterType().getName())
				.collect(Collectors.toSet());
		assertThat(typeNames, hasItem("Admission"));
		assertThat(typeNames, hasItem("Procedure Note"));
		assertThat(typeNames, hasItem("Discharge Summary"));
		assertThat(hospitalization.getEncounters(), hasSize(3));
	}
	
	@Test
	public void loadFixture_setsCorrectVisitType() {
		Patient devan = loader.loadFixture("fixtures/devan-modi.json");
		Map<String, Long> typeCount = Context.getVisitService().getVisitsByPatient(devan).stream()
				.map(v -> v.getVisitType().getName())
				.collect(Collectors.groupingBy(n -> n, Collectors.counting()));
		assertThat(typeCount.getOrDefault("Facility Visit", 0L), equalTo(1L));
		assertThat(typeCount.getOrDefault("OPD Visit", 0L), equalTo(4L));
		
		// The hospitalization must use the fixture's location, not the "Outpatient Clinic" fallback.
		Visit hospitalization = Context.getVisitService().getVisitsByPatient(devan).stream()
				.filter(v -> "Facility Visit".equals(v.getVisitType().getName()))
				.findFirst().orElseThrow(() -> new AssertionError("No Facility Visit (hospitalization) visit"));
		assertThat(hospitalization.getLocation().getName(), equalTo("Inpatient Ward"));
	}
	
	@Test
	public void loadFixture_fallsBackWhenVisitTypeMissing() {
		Patient saved = loader.loadFixture("fixtures/test-missing-visit-type.json");
		assertNotNull("Loader should fall back, not fail, on unknown visit type", saved);
		List<Visit> visits = Context.getVisitService().getVisitsByPatient(saved);
		assertThat("Visit should still be created with a fallback visit type", visits, hasSize(1));
		assertNotNull("Fallback visit type should be assigned", visits.get(0).getVisitType());
	}
	
	@Test
	public void loadFixture_throwsWhenEncounterDateOutsideVisitRange() {
		try {
			loader.loadFixture("fixtures/test-encounter-out-of-range.json");
			fail("Expected APIException for encounter date outside visit range");
		} catch (APIException expected) {
			assertThat(expected.getMessage(), containsString("falls outside visit range"));
		}
		assertNull("No partial patient should be persisted",
				Context.getPatientService().getPatientByUuid("00000000-3333-4444-5555-666666666666"));
	}
	
	@Test
	public void loadFixture_throwsWhenVisitStopBeforeStart() {
		try {
			loader.loadFixture("fixtures/test-stop-before-start.json");
			fail("Expected APIException for stop date before start date");
		} catch (APIException expected) {
			assertThat(expected.getMessage(), containsString("'stop' is before 'start'"));
		}
		assertNull("No partial patient should be persisted",
				Context.getPatientService().getPatientByUuid("00000000-4444-5555-6666-777777777777"));
	}
	
	@Test
	public void loadFixture_throwsWhenVisitMissingType() {
		try {
			loader.loadFixture("fixtures/test-missing-visit-type-key.json");
			fail("Expected APIException for visit missing 'type'");
		} catch (APIException expected) {
			assertThat(expected.getMessage(), containsString("'type'"));
		}
		assertNull("No partial patient should be persisted",
				Context.getPatientService().getPatientByUuid("00000000-5555-6666-7777-888888888888"));
	}
	
	@Test
	public void loadFixture_throwsWhenEncounterMissingType() {
		try {
			loader.loadFixture("fixtures/test-missing-encounter-type-key.json");
			fail("Expected APIException for encounter missing 'type'");
		} catch (APIException expected) {
			assertThat(expected.getMessage(), containsString("'type'"));
		}
		assertNull("No partial patient should be persisted",
				Context.getPatientService().getPatientByUuid("00000000-6666-7777-8888-999999999999"));
	}
	
	@Test
	public void loadFixture_throwsWhenDrugOrderDoseValueNonNumeric() {
		try {
			loader.loadFixture("fixtures/test-non-numeric-dose-value.json");
			fail("Expected APIException for non-numeric drug order doseValue");
		} catch (APIException expected) {
			assertThat(expected.getMessage(), containsString("doseValue"));
		}
		assertNull("No partial patient should be persisted",
				Context.getPatientService().getPatientByUuid("00000000-7777-8888-9999-aaaaaaaaaaaa"));
	}
	
	@Test
	public void loadFixture_throwsWhenAgeYearsAgoNotInteger() {
		try {
			loader.loadFixture("fixtures/test-non-integer-age.json");
			fail("Expected APIException for non-integer ageYearsAgo");
		} catch (APIException expected) {
			assertThat(expected.getMessage(), containsString("ageYearsAgo"));
		}
		assertNull("No partial patient should be persisted",
				Context.getPatientService().getPatientByUuid("00000000-8888-9999-aaaa-bbbbbbbbbbbb"));
	}
	
	@Test
	public void loadFixture_throwsWhenFixtureFileMissingOnClasspath() {
		try {
			loader.loadFixture("fixtures/does-not-exist.json");
			fail("Expected APIException for missing fixture resource");
		} catch (APIException expected) {
			assertThat(expected.getMessage(), containsString("not found"));
		}
	}
	
	@Test
	public void loadFixture_throwsWhenYearsAgoNonNumericInDateOffset() {
		try {
			loader.loadFixture("fixtures/test-non-numeric-years-ago.json");
			fail("Expected APIException for non-numeric yearsAgo in date offset");
		} catch (APIException expected) {
			assertThat(expected.getMessage(), containsString("yearsAgo"));
		}
		assertNull("No partial patient should be persisted",
				Context.getPatientService().getPatientByUuid("00000000-9999-aaaa-bbbb-cccccccccccc"));
	}
	
	@Test
	public void loadFixture_attachesVisitNoteFormOnlyToVisitNoteEncounters() {
		Patient patient = loader.loadFixture("fixtures/devan-modi.json");
		List<Encounter> all = Context.getEncounterService().getEncountersByPatient(patient);
		for (Encounter e : all) {
			if ("Visit Note".equals(e.getEncounterType().getName())) {
				assertNotNull("Visit Note encounter should have a form attached", e.getForm());
				assertThat(e.getForm().getName(), equalTo("Visit Note"));
			} else {
				assertNull("Non-Visit-Note encounter type '" + e.getEncounterType().getName()
						+ "' must not have a form attached", e.getForm());
			}
		}
	}
	
	@Test
	public void loadFixture_rollsBackAllWritesWhenApplyPhaseFails() {
		// The first drug order fails after the patient, conditions, encounter and obs are written.
		DemoDataConceptCache conceptCache = new DemoDataConceptCache();
		DemoOrderGenerator failingOrderGenerator = new DemoOrderGenerator() {
			
			@Override
			public DrugOrder createDatedDrugOrder(Encounter encounter, DrugOrderDescriptor spec) {
				throw new APIException("Simulated apply-phase failure");
			}
		};
		FixturePatientLoader failingLoader = new FixturePatientLoader(conceptCache, new DemoPatientGenerator(mockIss),
				new DemoConditionGenerator(), new DemoObsGenerator(conceptCache), new DemoProviderGenerator(),
				failingOrderGenerator, null);
		
		// The test method runs in its own transaction, which the loader's TransactionTemplate joins. A
		// real rollback marks that transaction rollback-only, so a commit attempt must fail.
		TestTransaction.flagForCommit();
		try {
			failingLoader.loadFixture("fixtures/devan-modi.json");
			fail("Expected the simulated apply-phase failure");
		}
		catch (APIException e) {
			assertThat(e.getMessage(), containsString("Simulated apply-phase failure"));
		}
		try {
			TestTransaction.end();
			fail("Expected the loader to mark the transaction rollback-only");
		}
		catch (UnexpectedRollbackException expected) {
			// The patient and all rows written before the failure were rolled back.
		}
		
		TestTransaction.start();
		assertNull("No partial patient row should remain after an apply-phase failure",
				Context.getPatientService().getPatientByUuid(DEVAN_PATIENT_UUID));
	}
}
