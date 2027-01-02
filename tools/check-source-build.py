"""Run bounded world-free companion regression entrypoints against only normal builder outputs."""
import argparse,json,subprocess,hashlib,re,sys,os,time
from concurrent.futures import ThreadPoolExecutor
from pathlib import Path

ROOT=Path(__file__).resolve().parents[1]
TESTS={'PlayerBotMetadataCheck':35,'PlayerBotRepositoryCheck':24,'PlayerBotPopulationCheck':83,'PlayerBotWorldCheck':110,'PlayerBotWorldTradeCheck':90,'PlayerBotWorldProgressCheck':32,'PlayerBotAssassinCheck':123,'PlayerBotGladiatorCheck':66,'PlayerBotTemplarCheck':71,'PlayerBotChanterCheck':89,'PlayerBotClericCheck':87,'PlayerBotSpiritmasterCheck':136,'PlayerBotSorcererCheck':54,'PlayerBotItemUseCheck':147,
 'PlayerBotRecallCheck':334,'PlayerBotTravelFormationCheck':707,'PlayerBotCastExecutionCheck':72,
 'PlayerBotTradeCheck':56,'PlayerBotEngineCheck':99,'PlayerBotStrategyCompositionCheck':49,
 'PlayerBotOffenseIntegrationCheck':44,'PlayerBotFollowSpeedCheck':6,'PlayerBotNavigationTrailCheck':17,
 'PlayerBotGroundNavigationCheck':81,'PlayerBotCollisionPerformanceCheck':448,'PlayerBotFormationCheck':314,'PlayerBotWorldPerformanceCheck':2994,'PlayerBotShutdownCheck':20,'PlayerBotWorldRepairCheck':24,'PlayerBotSharedRepairCheck':142,'PlayerBotPopulationPipelineCheck':13,'PlayerBotPopulationRotationCheck':537,'PlayerBotPlayerZoneCheck':144}

TESTS.update({'PlayerBotRosterBatchCheck':25, 'PlayerBotCheckpointCreationCheck':22, 'PlayerBotRaidCheck':1221})
TESTS['PlayerBotPopulationScaleCheck']=64
TESTS['PlayerBotPopulationRepositoryCheck']=78
TESTS['PlayerBotPopulationPipelineCheck']=21
TESTS['PlayerBotPopulationLifecycleCheck']=176
TESTS['PlayerBotPopulationLifecycleServiceCheck']=52
TESTS['PlayerBotParallelLoginCheck']=25
TESTS['PlayerBotSchedulerCpuCheck']=136
TESTS['PlayerBotWorldProgressCheck']=55
TESTS['PlayerBotCpuPlanningCheck']=43
TESTS['PlayerBotTravelAdmissionCheck']=24
TESTS['PlayerBotTerrainThroughputCheck']=24
TESTS['PlayerBotWarehouseCheck']=122
TESTS['PlayerBotMailCheck']=87
TESTS['PlayerBotFieldActivityCheck']=597
TESTS['PlayerBotLegionStorageCheck']=98
TESTS['PlayerBotLegionInvitationCheck']=157
TESTS['PlayerBotNamesCheck']=46
TESTS['PlayerBotPopulationFocusCheck']=8067
TESTS['PlayerBotPendingFocusCheck']=36
TESTS['PlayerBotPopulationMixCheck']=17
TESTS['PlayerBotActivityRegionCheck']=13
TESTS['PlayerBotResponsivenessCheck']=6013
TESTS['PlayerBotPopulationAdmissionCheck']=39024
TESTS['PlayerBotExecutionCheck']=39
TESTS['PlayerBotAuditCoverageCheck']=32
TESTS['PlayerBotConversationCheck']=18
TESTS['PlayerBotQuestObjectivesCheck']=38
TESTS['PlayerBotIdleCastingCheck']=114
TESTS['PlayerBotChanterCheck']=149
TESTS['PlayerBotFieldCombatCheck']=59
TESTS['PlayerBotNameLookupCheck']=53
TESTS['PlayerBotQuestCapabilityCheck']=40
TESTS['PlayerBotLegionPresenceCheck']=50
TESTS['PlayerBotAllianceControlCheck']=82
TESTS['PlayerBotDecisionIsolationCheck']=108
TESTS['PlayerBotDecisionWorkersCheck']=8313
TESTS['PlayerBotSupportOrderingCheck']=1019
TESTS['PlayerBotActiveWorkerCheck']=3166
TESTS['PlayerBotNpcPatrolCheck']=13
TESTS['PlayerBotRouteCadenceCheck']=70
TESTS['PlayerBotRouteContinuationCheck']=238
TESTS['PlayerBotNavigationHandoffCheck']=23
TESTS['PlayerBotNavigationBudgetCheck']=12832
TESTS['PlayerBotNavigationConfigCheck']=32
TESTS['PlayerBotConfigLocationCheck']=10
TESTS['PlayerBotPartialRouteCheck']=187
TESTS['PlayerBotEarlyRoutePrefetchCheck']=21
TESTS['PlayerBotTownPolicyCheck']=132
TESTS['PlayerBotTownServiceIntegrationCheck']=8
TESTS['PlayerBotPostKillTravelCheck']=61
TESTS['PlayerBotHealingPlanningCheck']=126
TESTS['PlayerBotUtilityPlanningCheck']=38
TESTS['PlayerBotNonCombatBuffCheck']=47
TESTS['PlayerBotDecisionNavigationCheck']=14
TESTS['PlayerBotNativeRouteYieldCheck']=104
TESTS['PlayerBotCapitalAreaCheck']=116
TESTS['PlayerBotCampDistributionCheck']=3020
TESTS['PlayerBotNavigationPendingCheck']=25
TESTS['PlayerBotFailedTravelCheck']=25
TESTS['PlayerBotCampLandingCheck']=27
TESTS['PlayerBotNavigationSearchCheck']=1229
TESTS['PlayerBotCombatGearCheck']=39
TESTS['PlayerBotCustodyCheck']=96
TESTS['PlayerBotItemViewCheck']=29
TESTS['PlayerBotSupportCooperationCheck']=61
TESTS['PlayerBotForcedFollowCheck']=20
TESTS['PlayerBotWeaponStanceCheck']=200
TESTS['PlayerBotHeightTraversalCheck']=109
TESTS['PlayerBotLedgeLeapCheck']=91
TESTS['PlayerBotLiveAuditCheck']=261
TESTS['QuestBonusPoolsCheck']=208
TESTS['PlayerBotBuildGearCheck']=27033
TESTS['PlayerBotLoadoutCheck']=100
TESTS['PlayerBotGearPolicyCheck']=133
TESTS['PlayerBotGoalHuntCheck']=62
TESTS['PlayerBotCampSafetyCheck']=68
TESTS['PlayerBotLocalWorkCheck']=15
TESTS['PlayerBotDetailTierCheck']=60
TESTS['PlayerBotSmoothTravelCheck']=78
TESTS['PlayerBotActivityChatCheck']=969
TESTS['PlayerBotMarketUpgradesCheck']=33
TESTS['PlayerBotPvpCheck']=72
TESTS['PlayerBotHelpTrackingCheck']=25
TESTS['PlayerBotSleepMotionCheck']=12
TESTS['PlayerBotLeaningsCheck']=15
TESTS['PlayerBotDuelsCheck']=49
TESTS['PlayerBotBattlegroundCheck']=38
TESTS['PlayerBotSiegesCheck']=59
TESTS['PlayerBotBasesCheck']=14
TESTS['PlayerBotBattlegroundObjectivesCheck']=8
TESTS['PlayerBotRunBriefingCheck']=14
TESTS['InstanceDifficultyCheck']=9
TESTS['PlayerBotHelpJournalCheck']=31
TESTS['PlayerBotHelpKickCheck']=41
TESTS['PlayerBotDredgionCheck']=205
TESTS['PlayerBotHelpSlotsCheck']=32
TESTS['PlayerBotBattlegroundMapsCheck']=144
TESTS['PlayerBotArenasCheck']=62
TESTS['PlayerBotPartyRewardsCheck']=12
TESTS['PlayerBotFindGroupLoopholesCheck']=57
TESTS['PlayerBotPvpTacticsCheck']=58
TESTS['PlayerBotWardenVillagesCheck']=17
TESTS['CentralMarketFeedbackCheck']=401
TESTS['BrokerRetirementCheck']=52
TESTS['PlayerBotProfessionCheck']=20107
TESTS['PlayerBotIdentityCheck']=20
TESTS['PlayerBotBystandersCheck']=14
TESTS['PlayerBotPortraitCheck']=9
TESTS['PlayerBotProfessionTaskCheck']=405
TESTS['PlayerBotInvisibleFloorCheck']=432
TESTS['PlayerBotRelocationTerrainCheck']=5988
TESTS['PlayerBotWholeRouteCheck']=36
TESTS['DynamicEventsCheck']=543
TESTS['PlayerBotProfessionTravelCheck']=34
TESTS['PlayerBotProfessionDecisionCheck']=24
TESTS['PlayerBotProfessionQualificationCheck']=367
TESTS['PlayerBotEntranceSummonCheck']=43
TESTS['PlayerBotTargetVisibilityCheck']=1845
TESTS['PlayerBotQuestSkillCounterCheck']=311
TESTS['PlayerBotQuestItemOfferCheck']=15
TESTS['PlayerBotQuestExchangeCheck']=48
TESTS['PlayerBotQuestCraftingCheck']=267
TESTS['PlayerBotQuestMaterialsCheck']=723
TESTS['PlayerBotNativeInteractionCheck']=24
TESTS['PlayerBotQuestFeatureConfigCheck']=429
TESTS['PlayerBotQuestPrerequisitesCheck']=170
TESTS['PlayerBotNativeQuestItemChainCheck']=168
TESTS['PlayerBotNativeCraftingTaskCheck']=60
TESTS['PlayerBotNativeGatheringTaskCheck']=107
TESTS['PlayerBotSkillAdaptersCheck']=702

TESTS['WarehouseDepositCheck']=685
TESTS.update({'PlayerBotEnhanceCheck':252,'EconomyAppraisalCheck':83919,'CentralMarketEnhancedCheck':139,'PlayerBotEconomyCheck':39,'PlayerBotMarketPricingCheck':28})
SERVICE_CHECKS={'EconomyAppraisalCheck','CentralMarketEnhancedCheck','BrokerRetirementCheck','CentralMarketFeedbackCheck'}

def check_package(name):
 return 'services/dynamicevents' if name=='DynamicEventsCheck' else 'services/item' if name=='WarehouseDepositCheck' else 'services' if name in SERVICE_CHECKS else 'services/playerbot'

def check_source(name):
 return ROOT/'game-server/test/com/aionemu/gameserver'/check_package(name)/(name+'.java')

QUEST_TESTS={'EltnenLifeStoneDiaryCheck':1881,'KaligaQuestCreditCheck':424,'KaligaEncounterCheck':68,'NativeQuestActionsCheck':4377}
QUEST_TESTS.update({'NativeSielQuestCheck':866,'NativeDispatchQuestCheck':552,'NativeDaevanionQuestCheck':2341,
 'NativeCountedHuntCheck':847,'NativeRaeQuestCheck':481,'NativeReportCircuitCheck':196,
 'NativeExpertQualificationCheck':430,'NativeTappingQuestCheck':70,'NativeMasterQualificationCheck':370})
QUEST_TESTS['NativeMasterFinalQualificationCheck']=252
QUEST_TESTS['NativeStoryRewardChoicesCheck']=328
QUEST_TESTS['NativeStoryFollowUpCheck']=58
TESTS['PlayerBotStoryRewardIntentCheck']=19
TESTS['PlayerBotNativeXmlQuestCheck']=80
TESTS['PlayerBotQuestObjectCommitmentCheck']=71
TESTS['PlayerBotQuestTransformationCheck']=80
TESTS['PlayerBotQuestItemTargetCheck']=50
TESTS['PlayerBotWardenDeathCheck']=18
# Suites that were compiled with the rest but never run here (found 12 Nov 2026). Registered once each passed
# against the normal build; the two still unregistered (RoadMerchantSale, WardenSql) need a scratch database.
TESTS.update({'PlayerBotAppearanceCheck':16,'PlayerBotCombatQuestCheck':24,'PlayerBotCompanionCheck':1386,'PlayerBotCreationMetadataCheck':11,
 'PlayerBotFormationLayoutCheck':1202,'PlayerBotGearSettingsCheck':35,'PlayerBotGenerationCheck':5,'PlayerBotHeapGuardCheck':14,
 'PlayerBotInventoryCheck':303,'PlayerBotMetadataPreferencesCheck':31,'PlayerBotPanelCheck':28,'PlayerBotBagCleanupCheck':34,'PlayerBotPlanningCheck':47,
 'PlayerBotPopulationQueueCheck':125,'PlayerBotRecruitmentCheck':10,'PlayerBotRevivalCheck':16,'PlayerBotRoadDutyCheck':385,
 'PlayerBotRoadLaneCheck':2006,'PlayerBotRoadNavigationCheck':14,'PlayerBotSettingsFilesCheck':15,'PlayerBotSteelRakeCaptainTacticsCheck':16,
 'PlayerBotSteelRakeCheck':28,'PlayerBotTankCheck':8,'PlayerBotTankPositionCheck':22,'PlayerBotTargetStrategiesCheck':19,
 'PlayerBotTargetValuesCheck':18,'PlayerBotTemporaryCheck':200,'PlayerBotDefenseCheck':34,'PlayerBotEncounterCheck':35,'PlayerBotEndgameEncountersCheck':86,
 'PlayerBotEnemyUtilityCheck':27,'PlayerBotHealingCheck':34,'PlayerBotOffenseCheck':978,'PlayerBotSkillsCheck':874,
 'PlayerBotHelpObjectiveCheck':54,'PlayerBotQuestLearningCheck':24,'PlayerBotVisionCheck':3740,'PlayerBotSuppliesCatalogCheck':45,
 'PlayerBotWardenExpansionCheck':379,'PlayerBotPositionCheck':38,'PlayerBotSpacingCheck':35,'PlayerBotPartyBehaviorCheck':52,
 'PlayerBotQuestSyncCheck':12,'PlayerBotPresetsCheck':24,'PlayerBotRosterRemovalCheck':16})
# Where the suites above read their files from.
GAME_SERVER_CWD={'PlayerBotHelpObjectiveCheck','PlayerBotQuestLearningCheck','PlayerBotVisionCheck'}
ROOT_CWD={'PlayerBotDefenseCheck','PlayerBotEncounterCheck','PlayerBotEndgameEncountersCheck','PlayerBotEnemyUtilityCheck','PlayerBotHealingCheck','PlayerBotOffenseCheck','PlayerBotSkillsCheck','PlayerBotWardenExpansionCheck','PlayerBotPartyBehaviorCheck'}
QUEST_TESTS['NativeKillObjectFamilyCheck']=490

def reviewed_native_fixtures():
 catalogue=ROOT/'tools/native-quest-fixtures.json'
 names=json.loads(catalogue.read_text())['handlers']
 assert len(names)==len(set(names)) and names, 'Ambiguous native fixture catalogue'
 assert all(name.startswith('game-server/data/handlers/quest/') and '..' not in Path(name).parts and '\\' not in name for name in names), 'Invalid native fixture path'
 return [ROOT/name for name in names]

def quest_fixtures():
 return [ROOT/'game-server/test/com/aionemu/gameserver/questEngine'/(name+'.java') for name in QUEST_TESTS]+[ROOT/'game-server/data/handlers'/name for name in ['quest/eltnen/_1035RefreshingtheSprings.java','quest/eltnen/_1038TheShadowsCommand.java','quest/heiron/_18602NightmareinShiningArmor.java','instance/KromedesTrialInstance.java','ai/GeneralNpcAI.java','ai/AggressiveNpcAI.java','ai/instance/kromedesTrial/KaligaAI.java',
  'quest/poeta/_1001TheKerubThreat.java','quest/poeta/_1002RequestoftheElim.java','quest/poeta/_1003IllegalLogging.java','quest/poeta/_1004NeutralizingOdium.java','quest/poeta/_1005BarringtheGate.java',
  'quest/ishalgen/_2001ThinkingAhead.java','quest/ishalgen/_2003TreasureOfTheDeceased.java','quest/ishalgen/_2004ACharmedCube.java','quest/ishalgen/_2005TeachingaLesson.java','quest/ishalgen/_2006HitThemWhereitHurts.java','quest/ishalgen/_2007WheresRaeThisTime.java','ai/ActionItemNpcAI.java','ai/quests/QuestItemNpcAI.java']]

def sha(path):
 with Path(path).open('rb') as stream:return hashlib.file_digest(stream,'sha256').hexdigest()

def fixtures():
 return sorted(set(sorted((ROOT/'game-server/test/com/aionemu/gameserver/services/playerbot').glob('*.java'))+[check_source(name) for name in SERVICE_CHECKS]+[ROOT/'game-server/test/com/aionemu/gameserver/services/EconomyStaticData.java',check_source('WarehouseDepositCheck'),check_source('DynamicEventsCheck'),ROOT/'game-server/test/com/aionemu/gameserver/ShutdownHookCheck.java']+quest_fixtures()+reviewed_native_fixtures()))

def binding(build):
 libs=__import__('importlib').import_module('build-manifest').libraries(build)
 paths=[Path(__file__),ROOT/'tools/check-database-shutdown.py',ROOT/'tools/java/DatabaseShutdownCheck.java',ROOT/'tools/check-player-skill-cancellation.py',ROOT/'tools/java/PlayerSkillCancellationCheck.java',*[ROOT/'tools'/name for name in ['build-manifest.py','test-source-release-methods.py','deliver-source-component.py','prepare-source-release.py','document-playerbot-config.py','release-game-server.py','verify-source-delivery.py','navmesh-release.py','quest-handler-inventory.py','check-source-static-data.py','check-source-browser.py','check-playerbot-ui-behavior.py']],build/'build-manifest.json',build/'game-server/game-server-4.8-SNAPSHOT.jar',build/'commons/commons-4.8-SNAPSHOT.jar',*fixtures(),*libs]
 from importlib import import_module
 restoration=import_module('check-npc-restoration')
 paths.extend([ROOT/'tools/check-npc-restoration.py',Path(restoration.shared.__file__),restoration.BASELINE,ROOT/'tools/native-quest-fixtures.json',ROOT/'tools/QuestHandlerActionInventory.java',ROOT/'tools/test-quest-action-inventory.py',ROOT/'tools/java/PlayerBotMaterialCatalogBuildCheck.java',ROOT/'tools/configure-playerbot-level-spread.py',ROOT/'tools/playerbot-config-paths.py',ROOT/'tools/move-playerbot-configuration.py',ROOT/'tools/navmesh-topology-release.py'])
 paths.append(ROOT/'tools/navmesh-animated-release.py')
 return {str(p.resolve()):sha(p) for p in paths}

def validate(build,out,evidence=None):
 from importlib import import_module
 assert json.loads((out/'npc-restoration.json').read_text())==import_module('check-npc-restoration').verify(build),'NPC restoration evidence changed'
 evidence=json.loads((out/'evidence.json').read_text()) if evidence is None else evidence
 assert evidence['version']==1 and evidence['inputs']==binding(build),'Regression inputs/artifacts changed'
 expected=TESTS|QUEST_TESTS|{'ShutdownHookCheck':14,'DatabaseShutdownCheck':17,'PlayerSkillCancellationCheck':41}
 assert set(evidence['suites'])==set(expected),'Missing/extra regression suites'
 checks=json.loads((out/'checks.json').read_text())
 assert set(checks)==set(expected),'Missing suite result'
 classes={str(p.relative_to(build/'checks')):sha(p) for p in sorted((build/'checks').rglob('*.class'))}
 assert classes and evidence['classes']==classes,'Compiled regression fixtures changed'
 tool=evidence['tooling'];assert tool['exitCode']==0 and tool['count']>0 and sha(out/'tooling.txt')==tool['reportSha256'],'Failed/changed tooling checks'
 assert 'OK' in (out/'tooling.txt').read_text().splitlines(),'Missing tooling success'
 assert int(re.search(r'Ran (\d+) tests', (out/'tooling.txt').read_text()).group(1))==tool['count'],'Wrong tooling count'
 assert sha(out/'compile.txt')==evidence['compileSha256'],'Fixture compilation evidence changed'
 for name,count in expected.items():
  suite=evidence['suites'][name]
  assert suite['exitCode']==0 and suite['count']==count,'Failed/wrong-count suite: '+name
  assert sha(out/(name+'.txt'))==suite['reportSha256'],'Regression report changed: '+name
  assert checks[name]==suite['result'] and checks[name].startswith('OK: '+str(count)+' '),'Wrong suite result: '+name
  assert checks[name] in (out/(name+'.txt')).read_text().splitlines(),'Missing successful result: '+name
 database=json.loads((out/'database-shutdown/evidence.json').read_text())
 assert database['mode']=='normal-builder-artifact' and database['count']==17,'Database shutdown must verify actual normal artifacts'
 for jar in [build/'game-server/game-server-4.8-SNAPSHOT.jar',build/'commons/commons-4.8-SNAPSHOT.jar']:
  assert database['inputs'].get(str(jar))==sha(jar),'Database shutdown artifact binding changed'
 assert all(sha(Path(path))==digest for path,digest in database['inputs'].items()),'Database shutdown inputs changed'
 assert database['reportSha256']==sha(out/'database-shutdown/checks.txt') and database['compileSha256']==sha(out/'database-shutdown/compile.txt'),'Database shutdown reports changed'
 assert database['abiSha256']==sha(out/'database-shutdown/abi.json'),'Database shutdown native descriptor evidence changed'
 assert database['classes']=={str(p.relative_to(out/'database-shutdown/classes')):sha(p) for p in sorted((out/'database-shutdown/classes').rglob('*.class'))},'Database shutdown fixture changed'
 assert database['classes'] and not any(name.replace('\\','/') in {'com/aionemu/commons/database/DatabaseFactory.class','com/aionemu/gameserver/ShutdownHook.class','com/aionemu/gameserver/utils/ThreadPoolManager.class'} for name in database['classes']),'Database shutdown fixture must not replace repaired JAR classes'
 cancellation=json.loads((out/'player-skill-cancellation/evidence.json').read_text())
 assert cancellation['mode']=='normal-builder-artifact' and cancellation['count']==41,'Player cancellation must verify actual normal artifacts'
 for jar in [build/'game-server/game-server-4.8-SNAPSHOT.jar',build/'commons/commons-4.8-SNAPSHOT.jar']:
  assert cancellation['inputs'].get(str(jar))==sha(jar),'Player cancellation artifact binding changed'
 assert all(sha(Path(path))==digest for path,digest in cancellation['inputs'].items()),'Player cancellation inputs changed'
 assert cancellation['result']==checks['PlayerSkillCancellationCheck'],'Player cancellation suite result changed'
 assert cancellation['checksSha256']==sha(out/'player-skill-cancellation/checks.txt') and cancellation['compileSha256']==sha(out/'player-skill-cancellation/compile.txt'),'Player cancellation reports changed'
 assert cancellation['abiSha256']==sha(out/'player-skill-cancellation/abi.json'),'Player cancellation native descriptor evidence changed'
 assert cancellation['classes']=={str(p.relative_to(out/'player-skill-cancellation/classes')):sha(p) for p in sorted((out/'player-skill-cancellation/classes').rglob('*.class'))},'Player cancellation fixture changed'
 assert cancellation['classes'] and not any(name.replace('\\','/')=='com/aionemu/gameserver/controllers/PlayerController.class' for name in cancellation['classes']),'Player cancellation fixture must not replace repaired JAR class'
 return evidence

# Measured seconds of the slowest suites (parallel-reruns.json slowestSeconds); only the start order uses them.
SLOW_FIRST={'PlayerBotRelocationTerrainCheck':131,'EconomyAppraisalCheck':17,'PlayerBotEnhanceCheck':16,'CentralMarketEnhancedCheck':16,
 'PlayerBotInvisibleFloorCheck':15,'QuestBonusPoolsCheck':9}
def main():
 if not __debug__:raise RuntimeError('Regression validation cannot run with Python optimization enabled')
 p=argparse.ArgumentParser(description=__doc__);p.add_argument('--build',type=Path,required=True);p.add_argument('--output',type=Path,required=True);p.add_argument('--only',nargs='+',choices=sorted(TESTS))
 # Suites run as separate processes; several at once only saves waiting. Same commands, flags, classpath and
 # working folders; results are recorded in the original order. --jobs 1 is the original one-by-one run.
 p.add_argument('--jobs',type=int,default=min(6,max(1,(os.cpu_count() or 2)//2)),help='suite processes at once (1 = sequential)');a=p.parse_args()
 jobs=max(1,a.jobs);phases={};started=time.monotonic()
 def phase(name):phases[name]=round(time.monotonic()-started,1)
 build=a.build.resolve();out=a.output.resolve();out.mkdir(parents=True,exist_ok=True)
 # Never leave a previous successful report usable after a failed rerun.
 (out/'evidence.json').unlink(missing_ok=True)
 (out/'failures.json').unlink(missing_ok=True)
 failures={}
 def require_success():
  if failures:
   (out/'failures.json').write_text(json.dumps(failures,indent=2))
   raise AssertionError('Failed regression checks: '+', '.join(failures)+'; see '+str(out/'failures.json'))
 if a.only:
  if len(a.only)!=len(set(a.only)):p.error('--only names must be unique')
  from importlib import import_module
  import_module('build-manifest').verify(build)
  selected_sources=[check_source(name) for name in a.only]
  if set(a.only)&(SERVICE_CHECKS|{'PlayerBotEnhanceCheck'}):selected_sources.append(ROOT/'game-server/test/com/aionemu/gameserver/services/EconomyStaticData.java')
  before={str(path):sha(path) for path in [Path(__file__),*selected_sources]}
 else:
  before=binding(build)
 from importlib import import_module
 if not a.only:
  (out/'npc-restoration.json').write_text(json.dumps(import_module('check-npc-restoration').verify(build),indent=2))
  tooling=subprocess.run([sys.executable,str(ROOT/'tools/test-source-release-methods.py')],cwd=ROOT,capture_output=True,text=True)
  (out/'tooling.txt').write_text(tooling.stdout+tooling.stderr)
  if tooling.returncode:failures['tooling']=dict(exitCode=tooling.returncode,report=str(out/'tooling.txt'))
  tool_count=int(re.search(r'Ran (\d+) tests',tooling.stderr).group(1))
 libs=__import__('importlib').import_module('build-manifest').libraries(build)
 cp=';'.join(map(str,[build/'checks',build/'game-server/game-server-4.8-SNAPSHOT.jar',build/'commons/commons-4.8-SNAPSHOT.jar',*libs]))
 (build/'checks').mkdir(exist_ok=True)
 # Recompilation cannot run a stale class whose fixture source was removed.
 for compiled in (build/'checks').rglob('*.class'):compiled.unlink()
 phase('setup (restoration, tooling)')
 argfile=out/'javac.args'
 argfile.write_text('\n'.join('"'+str(p).replace('\\','/')+'"' for p in (selected_sources if a.only else fixtures())))
 compile_result=subprocess.run(['javac','-cp',cp,'-sourcepath',str(ROOT/'game-server/test')+';'+str(ROOT/'game-server/data/handlers'),'-d',str(build/'checks'),'@'+str(argfile)],cwd=ROOT,capture_output=True,text=True)
 (out/'compile.txt').write_text(compile_result.stdout+compile_result.stderr);phase('fixture compile')
 if compile_result.returncode:
  failures['compilation']=dict(exitCode=compile_result.returncode,report=str(out/'compile.txt'))
  require_success()
 reports={};suites={};reruns={};seconds={}
 def passed(count,result):
  return not result.returncode and any(line.startswith('OK: '+str(count)+' ') for line in result.stdout.splitlines())
 def launch(tasks):
  """tasks: (test, count, command, cwd). Every suite runs exactly as before; a suite that fails beside others
  is run again alone, as the sequential runner ran it, and that result counts. Both outcomes are kept in
  parallel-reruns.json, so a suite that only fails in company is visible, never hidden."""
  def run(task):
   began=time.monotonic();result=subprocess.run(task[2],cwd=task[3],capture_output=True,text=True);seconds[task[0]]=round(time.monotonic()-began,1);return result
  if jobs==1:results=[run(task) for task in tasks]
  else:
   # Longest suites start first so the slowest one overlaps the rest (measured 8 Nov: relocation terrain 131 s of
   # 599 s); results still come back in the original order.
   order=sorted(range(len(tasks)),key=lambda i:(-SLOW_FIRST.get(tasks[i][0],0),i))
   with ThreadPoolExecutor(max_workers=jobs) as pool:
    futures={i:pool.submit(run,tasks[i]) for i in order}
    results=[futures[i].result() for i in range(len(tasks))]
  for task,result in zip(tasks,results):
   test,count=task[0],task[1]
   if jobs>1 and not passed(count,result):
    alone=run(task)
    reruns[test]=dict(parallelExit=result.returncode,parallelPassed=False,aloneExit=alone.returncode,alonePassed=passed(count,alone))
    result=alone
   record(test,count,result)
 def record(test,count,result):
  report=out/(test+'.txt')
  report.write_text(result.stdout+result.stderr,encoding='utf-8')
  conclusion=next((line for line in result.stdout.splitlines() if line.startswith('OK: '+str(count)+' ')),None)
  if result.returncode or conclusion is None or not conclusion.startswith('OK: '+str(count)+' '):
   failures[test]=dict(exitCode=result.returncode,expectedCount=count,result=conclusion,report=str(report))
  else:
   reports[test]=conclusion
   suites[test]=dict(exitCode=0,count=count,result=conclusion,reportSha256=sha(report))
 tasks=[]
 for test,count in ((name,TESTS[name]) for name in a.only) if a.only else TESTS.items():
  cwd=ROOT/'game-server' if test in {'PlayerBotBuildGearCheck','PlayerBotLoadoutCheck','PlayerBotEnhanceCheck'}|SERVICE_CHECKS|GAME_SERVER_CWD else ROOT if test in ROOT_CWD|{'PlayerBotWorldProgressCheck','PlayerBotAssassinCheck','PlayerBotGladiatorCheck','PlayerBotTemplarCheck','PlayerBotChanterCheck','PlayerBotClericCheck','PlayerBotSpiritmasterCheck','PlayerBotSorcererCheck',
   'PlayerBotQuestCraftingCheck','PlayerBotQuestPrerequisitesCheck','PlayerBotNativeCraftingTaskCheck','PlayerBotNativeXmlQuestCheck'} else build/'checks'
  args=[str(ROOT/'game-server')] if test in {'PlayerBotInvisibleFloorCheck','PlayerBotSmoothTravelCheck','PlayerBotActivityChatCheck','PlayerBotRelocationTerrainCheck','PlayerBotWholeRouteCheck','DynamicEventsCheck','PlayerBotProfessionDecisionCheck','PlayerBotProfessionQualificationCheck','PlayerBotIdentityCheck','PlayerBotBystandersCheck','PlayerBotCampSafetyCheck','PlayerBotLocalWorkCheck','PlayerBotDetailTierCheck','PlayerBotMarketUpgradesCheck','PlayerBotPvpCheck','PlayerBotHelpTrackingCheck','PlayerBotSleepMotionCheck','PlayerBotLeaningsCheck','PlayerBotDuelsCheck','PlayerBotBattlegroundCheck','PlayerBotSiegesCheck','PlayerBotBasesCheck','PlayerBotBattlegroundObjectivesCheck','PlayerBotRunBriefingCheck','InstanceDifficultyCheck','PlayerBotHelpJournalCheck','PlayerBotHelpKickCheck','PlayerBotDredgionCheck','PlayerBotHelpSlotsCheck','PlayerBotBattlegroundMapsCheck','PlayerBotArenasCheck','PlayerBotPartyRewardsCheck','PlayerBotFindGroupLoopholesCheck','PlayerBotPvpTacticsCheck','PlayerBotWardenVillagesCheck','PlayerBotPortraitCheck','PlayerBotProfessionCheck','QuestBonusPoolsCheck','PlayerBotRepositoryCheck','PlayerBotPlayerZoneCheck','PlayerBotAuditCoverageCheck','PlayerBotIdleCastingCheck','PlayerBotTravelFormationCheck','PlayerBotCombatGearCheck','PlayerBotTargetVisibilityCheck','PlayerBotStoryRewardIntentCheck','PlayerBotQuestTransformationCheck','PlayerBotQuestItemTargetCheck','PlayerBotNpcPatrolNativeSpawnCheck','PlayerBotNpcPatrolAdmissionCheck','PlayerBotNativeRouteYieldCheck','PlayerBotCapitalAreaCheck','PlayerBotConfigLocationCheck','PlayerBotCampDistributionCheck','PlayerBotNonCombatBuffCheck','PlayerBotTownPolicyCheck','PlayerBotSkillAdaptersCheck'} else []
  # The supplies catalogue reads static data; the Warden expansion suite checks with Java assertions and works in its own folder.
  if test=='PlayerBotSuppliesCatalogCheck':args=[str(ROOT/'game-server/data/static_data')]
  if test=='PlayerBotWardenExpansionCheck':args=[str(out/'warden-expansion-work')]
  flags=['-ea'] if test=='PlayerBotWardenExpansionCheck' else []
  tasks.append((test,count,['java','-Xverify:all',*flags,'-cp',cp,'com.aionemu.gameserver.'+check_package(test).replace('/','.')+'.'+test,*args],cwd))
 launch(tasks);phase('suites')
 def note_reruns():
  slowest=dict(sorted(seconds.items(),key=lambda item:-item[1])[:15])
  (out/'parallel-reruns.json').write_text(json.dumps(dict(jobs=jobs,reruns=reruns,phases=phases,slowestSeconds=slowest,suiteSecondsTotal=round(sum(seconds.values()),1)),indent=2))
  for test,rerun in reruns.items():
   print(('NOTE: '+test+' failed beside other suites but passed alone' if rerun['alonePassed'] else 'FAIL: '+test+' failed in parallel and alone'),file=sys.stderr)
 if a.only:
  note_reruns()
  require_success()
  assert before=={path:sha(path) for path in before},'Selected check sources changed during validation'
  import_module('build-manifest').verify(build)
  (out/'selected-checks.json').write_text(json.dumps(dict(scope='selected existing suites only',inputs=before,suites=suites,jarSha256=sha(build/'game-server/game-server-4.8-SNAPSHOT.jar')),indent=2))
  for result in reports.values():print(result)
  print('OK: '+str(len(reports))+' selected artifact-bound suites; full suite not run')
  return
 tasks=[]
 for test,count in QUEST_TESTS.items():
  args=[str(ROOT/'game-server')] if test=='KaligaEncounterCheck' or test.startswith('Native') else []
  tasks.append((test,count,['java','-Xverify:all','-cp',cp,'com.aionemu.gameserver.questEngine.'+test,*args],build/'checks'))
 launch(tasks);phase('quest suites')
 note_reruns()
 # These three stay one at a time, after everything else, as before: they start and stop real services.
 result=subprocess.run(['java','-Xverify:all','-cp',cp,'com.aionemu.gameserver.ShutdownHookCheck'],cwd=build/'checks',capture_output=True,text=True)
 record('ShutdownHookCheck',14,result)
 database=subprocess.run([sys.executable,str(ROOT/'tools/check-database-shutdown.py'),'--build',str(build),'--output',str(out/'database-shutdown')],cwd=ROOT,capture_output=True,text=True)
 record('DatabaseShutdownCheck',17,database)
 cancellation=subprocess.run([sys.executable,str(ROOT/'tools/check-player-skill-cancellation.py'),'--build',str(build),'--output',str(out/'player-skill-cancellation')],cwd=ROOT,capture_output=True,text=True)
 record('PlayerSkillCancellationCheck',41,cancellation)
 require_success()
 assert before==binding(build),'Regression inputs changed while checks ran'
 (out/'checks.json').write_text(json.dumps(reports,indent=2))
 evidence=dict(version=1,inputs=before,suites=suites,tooling=dict(exitCode=0,count=tool_count,reportSha256=sha(out/'tooling.txt')),compileSha256=sha(out/'compile.txt'),classes={str(p.relative_to(build/'checks')):sha(p) for p in sorted((build/'checks').rglob('*.class'))})
 validate(build,out,evidence)
 (out/'evidence.json').write_text(json.dumps(evidence,indent=2))
 print('OK: all '+str(len(reports))+' artifact-bound source-builder regression suites pass; no world/DB/native casts')

if __name__=='__main__':main()
