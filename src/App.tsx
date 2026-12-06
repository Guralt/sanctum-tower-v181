import { useState, useEffect } from 'react';
import {
  Shield,
  Snowflake,
  Play,
  Pause,
  Square,
  SlidersHorizontal,
  Move,
  Menu,
  Plus,
  ArrowLeft,
  ArrowRight,
  Eye,
  EyeOff,
  Radio,
  Sparkles,
  MousePointerClick,
  Touchpad,
  Timer,
  Trash2,
  Edit3,
  Smartphone,
  CheckCircle2,
  AlertTriangle,
  GitBranch,
  Terminal,
  Zap
} from 'lucide-react';

interface SimulatedStep {
  id: string;
  type: 'click' | 'swipe' | 'pause';
  x?: number;
  y?: number;
  fromX?: number;
  fromY?: number;
  toX?: number;
  toY?: number;
  durationMs: number;
  label: string;
}

interface SimulatedApp {
  id: string;
  name: string;
  packageName: string;
  iconBg: string;
  isFrozen: boolean;
  isWhitelisted: boolean;
  cacheSizeMb: number;
}

export default function App() {
  const [activeTab, setActiveTab] = useState<'overlay' | 'freeze' | 'oem' | 'build'>('overlay');

  // Overlay state simulator
  const [scenarioName, setScenarioName] = useState('Daily Farming Macro');
  const [scenarioInterval, setScenarioInterval] = useState(150);
  const [repeatCount, setRepeatCount] = useState(0); // 0 = infinite
  const [randomize, setRandomize] = useState(true);

  const [steps, setSteps] = useState<SimulatedStep[]>([
    {
      id: 'step-1',
      type: 'click',
      x: 540,
      y: 960,
      durationMs: 50,
      label: 'Main Stage Confirm'
    },
    {
      id: 'step-2',
      type: 'pause',
      durationMs: 1200,
      label: 'Transition Wait'
    },
    {
      id: 'step-3',
      type: 'swipe',
      fromX: 200,
      fromY: 1200,
      toX: 880,
      toY: 1200,
      durationMs: 400,
      label: 'Scroll Stage Select'
    },
    {
      id: 'step-4',
      type: 'click',
      x: 720,
      y: 1440,
      durationMs: 60,
      label: 'Sweep Start Button'
    }
  ]);

  const [selectedStepIdx, setSelectedStepIdx] = useState(0);
  const [isRunning, setIsRunning] = useState(false);
  const [cycleCount, setCycleCount] = useState(0);
  const [inSubmenu, setInSubmenu] = useState(false);
  const [isOverlayHidden, setIsOverlayHidden] = useState(false);
  const [isRecording, setIsRecording] = useState(false);
  const [showSettingsModal, setShowSettingsModal] = useState(false);
  const [showAddTypeModal, setShowAddTypeModal] = useState(false);
  const [showEditStepModal, setShowEditStepModal] = useState(false);
  const [activeTestStepId, setActiveTestStepId] = useState<string | null>(null);

  // Freeze simulator state
  const [apps, setApps] = useState<SimulatedApp[]>([
    { id: '1', name: 'Social Messenger', packageName: 'com.social.network', iconBg: '#1E3A8A', isFrozen: false, isWhitelisted: true, cacheSizeMb: 142 },
    { id: '2', name: 'Gacha Archive', packageName: 'com.nexon.bluearchive', iconBg: '#0369A1', isFrozen: false, isWhitelisted: false, cacheSizeMb: 520 },
    { id: '3', name: 'Streaming Client', packageName: 'tv.kivotos.stream', iconBg: '#7C3AED', isFrozen: true, isWhitelisted: false, cacheSizeMb: 88 },
    { id: '4', name: 'Shopping Hub', packageName: 'com.store.mall', iconBg: '#B45309', isFrozen: true, isWhitelisted: false, cacheSizeMb: 210 },
    { id: '5', name: 'Background Bloatware', packageName: 'com.vendor.telemetry', iconBg: '#991B1B', isFrozen: true, isWhitelisted: false, cacheSizeMb: 64 },
  ]);
  const [freezeSearch, setFreezeSearch] = useState('');
  const [freezeNotice, setFreezeNotice] = useState<string | null>(null);

  // Auto-run simulator loop
  useEffect(() => {
    let timer: number | undefined;
    if (isRunning) {
      timer = window.setInterval(() => {
        setCycleCount((c) => c + 1);
      }, Math.max(scenarioInterval, 600));
    }
    return () => {
      if (timer) clearInterval(timer);
    };
  }, [isRunning, scenarioInterval]);

  const handleToggleFreeze = (id: string) => {
    setApps((prev) =>
      prev.map((a) => {
        if (a.id === id) {
          const next = !a.isFrozen;
          setFreezeNotice(`${a.name} is now ${next ? 'FROZEN' : 'ACTIVE'}`);
          setTimeout(() => setFreezeNotice(null), 2500);
          return { ...a, isFrozen: next };
        }
        return a;
      })
    );
  };

  const handleTrimCaches = () => {
    const total = apps.reduce((acc, a) => acc + a.cacheSizeMb, 0);
    setApps((prev) => prev.map((a) => ({ ...a, cacheSizeMb: 0 })));
    setFreezeNotice(`Trimmed ${total} MB cache across ${apps.length} apps`);
    setTimeout(() => setFreezeNotice(null), 3000);
  };

  const handleForceStopAll = () => {
    setFreezeNotice(`Force-stopped background non-whitelisted apps`);
    setTimeout(() => setFreezeNotice(null), 3000);
  };

  const handleTestStep = (step: SimulatedStep) => {
    setActiveTestStepId(step.id);
    setTimeout(() => {
      setActiveTestStepId(null);
    }, 700);
  };

  const handleAddStep = (type: 'click' | 'swipe' | 'pause') => {
    setShowAddTypeModal(false);
    const newId = `step-${Date.now()}`;
    let newStep: SimulatedStep;
    if (type === 'click') {
      newStep = { id: newId, type: 'click', x: 500, y: 800, durationMs: 50, label: `Click #${steps.length + 1}` };
    } else if (type === 'swipe') {
      newStep = { id: newId, type: 'swipe', fromX: 200, fromY: 600, toX: 600, toY: 600, durationMs: 350, label: `Swipe #${steps.length + 1}` };
    } else {
      newStep = { id: newId, type: 'pause', durationMs: 1000, label: `Pause #${steps.length + 1}` };
    }
    const nextList = [...steps];
    const insertPos = selectedStepIdx + 1;
    nextList.splice(insertPos, 0, newStep);
    setSteps(nextList);
    setSelectedStepIdx(insertPos);
  };

  const handleDeleteCurrentStep = () => {
    if (steps.length === 0) return;
    const next = steps.filter((_, idx) => idx !== selectedStepIdx);
    setSteps(next);
    setSelectedStepIdx(Math.max(0, Math.min(selectedStepIdx, next.length - 1)));
  };

  const currentStep = steps[selectedStepIdx] || null;

  return (
    <div className="min-h-screen bg-[#0A1120] text-[#EEF5FF] flex flex-col antialiased">
      {/* Top App Bar */}
      <header className="border-b border-[#1E3557] bg-[#0F1A2E] px-4 py-3 sm:px-6 sticky top-0 z-50">
        <div className="max-w-7xl mx-auto flex flex-wrap items-center justify-between gap-4">
          <div className="flex items-center space-x-3">
            <div className="w-10 h-10 rounded-xl bg-[#162540] border border-[#5CC8FF]/40 flex items-center justify-center text-[#5CC8FF] shadow-[0_0_12px_rgba(92,200,255,0.25)]">
              <Shield className="w-5 h-5 text-[#5CC8FF]" />
            </div>
            <div>
              <div className="flex items-center space-x-2">
                <h1 className="font-bold text-lg text-[#EEF5FF] tracking-tight">Sanctum Tower</h1>
                <span className="px-2 py-0.5 text-xs font-semibold rounded bg-[#162540] text-[#5CC8FF] border border-[#5CC8FF]/30">
                  v1.32 (Build 33)
                </span>
                <span className="hidden sm:inline-block px-2 py-0.5 text-xs rounded bg-[#162540] text-[#93B4D8] border border-[#1E3557]">
                  com.sanctum.tower
                </span>
              </div>
              <p className="text-xs text-[#93B4D8]">
                Blue Archive Night Glass • Hail Freeze Core + Mirage Protocol &amp; Shield v1.32 + Smart-AutoClicker
              </p>
            </div>
          </div>

          {/* Navigation Tabs */}
          <nav className="flex items-center bg-[#162540] p-1 rounded-lg border border-[#1E3557]">
            <button
              onClick={() => setActiveTab('overlay')}
              className={`flex items-center space-x-1.5 px-3 py-1.5 rounded-md text-xs font-medium transition-all ${
                activeTab === 'overlay'
                  ? 'bg-[#5CC8FF] text-[#0A1120] font-semibold shadow-sm'
                  : 'text-[#93B4D8] hover:text-[#EEF5FF]'
              }`}
            >
              <Radio className="w-3.5 h-3.5" />
              <span>Auto Clicker v1.17</span>
            </button>
            <button
              onClick={() => setActiveTab('freeze')}
              className={`flex items-center space-x-1.5 px-3 py-1.5 rounded-md text-xs font-medium transition-all ${
                activeTab === 'freeze'
                  ? 'bg-[#5CC8FF] text-[#0A1120] font-semibold shadow-sm'
                  : 'text-[#93B4D8] hover:text-[#EEF5FF]'
              }`}
            >
              <Snowflake className="w-3.5 h-3.5" />
              <span>Freeze & One-Click</span>
            </button>
            <button
              onClick={() => setActiveTab('oem')}
              className={`flex items-center space-x-1.5 px-3 py-1.5 rounded-md text-xs font-medium transition-all ${
                activeTab === 'oem'
                  ? 'bg-[#5CC8FF] text-[#0A1120] font-semibold shadow-sm'
                  : 'text-[#93B4D8] hover:text-[#EEF5FF]'
              }`}
            >
              <Smartphone className="w-3.5 h-3.5" />
              <span>Vivo/OPPO Fix</span>
            </button>
            <button
              onClick={() => setActiveTab('build')}
              className={`flex items-center space-x-1.5 px-3 py-1.5 rounded-md text-xs font-medium transition-all ${
                activeTab === 'build'
                  ? 'bg-[#5CC8FF] text-[#0A1120] font-semibold shadow-sm'
                  : 'text-[#93B4D8] hover:text-[#EEF5FF]'
              }`}
            >
              <GitBranch className="w-3.5 h-3.5" />
              <span>Build & Release</span>
            </button>
          </nav>
        </div>
      </header>

      {/* Main Content Area */}
      <main className="flex-1 max-w-7xl w-full mx-auto p-4 sm:p-6 lg:p-8">
        {/* TAB 1: AUTO CLICKER V1.17 OVERLAY SIMULATOR */}
        {activeTab === 'overlay' && (
          <div className="space-y-6">
            {/* Context Notice */}
            <div className="bg-[#0F1A2E] border border-[#1E3557] rounded-xl p-4 flex flex-col md:flex-row items-start md:items-center justify-between gap-4">
              <div className="flex items-start space-x-3">
                <div className="p-2 bg-[#162540] rounded-lg border border-[#5CC8FF]/30 text-[#5CC8FF] mt-0.5">
                  <Sparkles className="w-5 h-5" />
                </div>
                <div>
                  <h2 className="text-sm font-semibold text-[#EEF5FF]">
                    Rebuilt 5-Button Vertical Toolbar (Klick&apos;r Architecture)
                  </h2>
                  <p className="text-xs text-[#93B4D8] mt-0.5 max-w-2xl">
                    In v1.17, Simple mode features the faithful 5-button vertical Main Toolbar and 5-button Actions Submenu with zero blur, Blue Archive Night glass theme, in-overlay scenario settings, and fullscreen brief preview.
                  </p>
                </div>
              </div>
              <div className="flex items-center space-x-2 text-xs">
                <span className="px-2.5 py-1 bg-[#162540] text-[#79D2FF] rounded-md border border-[#1E3557] font-mono">
                  Orientation Clamped
                </span>
                <span className="px-2.5 py-1 bg-[#162540] text-[#79D2FF] rounded-md border border-[#1E3557] font-mono">
                  TYPE_APPLICATION_OVERLAY
                </span>
              </div>
            </div>

            <div className="grid grid-cols-1 lg:grid-cols-12 gap-6 items-start">
              {/* Phone Frame Simulator (7 Cols) */}
              <div className="lg:col-span-7 flex flex-col items-center">
                <div className="w-full max-w-md bg-[#020611] rounded-[2.5rem] p-3 shadow-2xl border-4 border-[#1E3557] relative overflow-hidden aspect-[9/18]">
                  {/* Speaker & camera cutout */}
                  <div className="absolute top-4 left-1/2 -translate-x-1/2 w-28 h-5 bg-[#0A1120] rounded-full z-40 border border-[#1E3557] flex items-center justify-center">
                    <div className="w-3 h-3 rounded-full bg-[#020611] border border-[#1E3557]/80" />
                  </div>

                  {/* Simulated Mobile Screen Content */}
                  <div className="w-full h-full bg-gradient-to-b from-[#0A1120] to-[#080D1A] rounded-[2rem] relative overflow-hidden flex flex-col pt-10 pb-6 px-4">
                    {/* Status bar */}
                    <div className="flex justify-between items-center text-[10px] text-[#93B4D8] px-2 mb-4 font-mono">
                      <span>02:30 WIB</span>
                      <div className="flex items-center space-x-1.5">
                        <span className="text-[9px]">4G</span>
                        <span>100%</span>
                      </div>
                    </div>

                    {/* Underlying Mock Game / App UI */}
                    <div className="flex-1 rounded-xl bg-[#0F1A2E]/80 border border-[#1E3557] p-4 flex flex-col justify-between select-none relative">
                      <div className="space-y-2">
                        <div className="flex items-center justify-between">
                          <span className="text-xs font-bold text-[#5CC8FF] uppercase tracking-wider">Kivotos Campaign 12-5</span>
                          <span className="text-[10px] bg-[#162540] text-[#93B4D8] px-2 py-0.5 rounded border border-[#1E3557]">Stage Boss</span>
                        </div>
                        <div className="h-2 w-full bg-[#162540] rounded-full overflow-hidden">
                          <div className="h-full bg-gradient-to-r from-[#5CC8FF] to-[#79D2FF] w-3/4" />
                        </div>
                      </div>

                      {/* Canvas Overlay Preview (Step Visuals) */}
                      {!isOverlayHidden && currentStep && (
                        <div className="absolute inset-0 pointer-events-none flex flex-col items-center justify-center">
                          {currentStep.type === 'click' && (
                            <div className="relative flex items-center justify-center">
                              {/* Pulsing Outer Halo */}
                              <div
                                className={`w-16 h-16 rounded-full border-2 border-[#5CC8FF] bg-[#5CC8FF]/20 flex items-center justify-center transition-all ${
                                  activeTestStepId === currentStep.id ? 'scale-125 bg-[#5CC8FF]/50 ring-4 ring-[#79D2FF]' : 'animate-pulse'
                                }`}
                              >
                                <div className="w-2 h-2 rounded-full bg-white shadow-[0_0_8px_#5CC8FF]" />
                              </div>
                              <div className="absolute -top-7 px-2 py-0.5 rounded bg-[#162540] text-[10px] text-[#5CC8FF] border border-[#5CC8FF]/40 font-mono">
                                #{selectedStepIdx + 1} Click ({currentStep.x}, {currentStep.y})
                              </div>
                            </div>
                          )}

                          {currentStep.type === 'swipe' && (
                            <div className="w-full px-8 relative flex items-center justify-center">
                              <div className="w-full h-1 bg-gradient-to-r from-emerald-500 via-[#5CC8FF] to-red-500 relative flex items-center">
                                {/* Start marker */}
                                <div className="absolute left-0 w-6 h-6 -translate-x-1/2 rounded-full bg-emerald-500 text-[10px] text-white font-bold flex items-center justify-center shadow">
                                  S
                                </div>
                                {/* End marker */}
                                <div className="absolute right-0 w-6 h-6 translate-x-1/2 rounded-full bg-red-500 text-[10px] text-white font-bold flex items-center justify-center shadow">
                                  E
                                </div>
                                {/* Animated traveler */}
                                <div className="absolute left-1/2 w-4 h-4 -translate-x-1/2 rounded-full bg-white shadow-[0_0_10px_#5CC8FF] animate-ping" />
                              </div>
                              <div className="absolute -top-8 px-2 py-0.5 rounded bg-[#162540] text-[10px] text-[#5CC8FF] border border-[#5CC8FF]/40 font-mono">
                                #{selectedStepIdx + 1} Swipe ({currentStep.durationMs}ms)
                              </div>
                            </div>
                          )}

                          {currentStep.type === 'pause' && (
                            <div className="px-3 py-1.5 rounded-lg bg-[#162540] border border-[#5CC8FF]/40 flex items-center space-x-2 text-xs text-[#EEF5FF] shadow-lg">
                              <Timer className="w-4 h-4 text-[#5CC8FF]" />
                              <span>Pause: {currentStep.durationMs} ms</span>
                            </div>
                          )}
                        </div>
                      )}

                      {/* Mock in-game sweep buttons */}
                      <div className="space-y-2">
                        <div className="flex justify-between items-center text-[10px] text-[#93B4D8]">
                          <span>Stamina: 120 / 120</span>
                          <span>Auto-Repeat: ON</span>
                        </div>
                        <div className="grid grid-cols-2 gap-2">
                          <button className="py-2.5 rounded-lg bg-[#162540] border border-[#1E3557] text-xs text-[#93B4D8] font-medium">
                            Form Team
                          </button>
                          <button className="py-2.5 rounded-lg bg-[#5CC8FF]/20 border border-[#5CC8FF]/40 text-xs text-[#5CC8FF] font-semibold">
                            Start Battle
                          </button>
                        </div>
                      </div>
                    </div>

                    {/* FLOATING TOOLBAR (Klick'r faithful 5-button vertical toolbar) */}
                    <div className="absolute right-4 top-24 z-30 flex flex-col items-center">
                      {!inSubmenu ? (
                        /* MAIN 5-BUTTON TOOLBAR */
                        <div className="flex flex-col items-center p-1.5 rounded-full bg-[#111E36] border border-[#7AD7FF]/50 shadow-[0_4px_16px_rgba(0,0,0,0.6)] space-y-2 select-none">
                          {/* 1. Play / Pause Button with Vector Morph */}
                          <button
                            onClick={() => setIsRunning(!isRunning)}
                            disabled={steps.length === 0}
                            title={isRunning ? 'Pause' : 'Start'}
                            className={`w-10 h-10 rounded-full flex items-center justify-center transition-all ${
                              steps.length === 0
                                ? 'opacity-40 cursor-not-allowed bg-[#162540] text-[#93B4D8]'
                                : isRunning
                                ? 'bg-amber-500/20 text-amber-400 border border-amber-500/40 hover:bg-amber-500/30'
                                : 'bg-[#5CC8FF]/20 text-[#5CC8FF] border border-[#5CC8FF]/50 hover:bg-[#5CC8FF]/30'
                            }`}
                          >
                            {isRunning ? <Pause className="w-5 h-5 fill-current" /> : <Play className="w-5 h-5 fill-current ml-0.5" />}
                          </button>

                          {/* While running, items 2..4 are hidden (1:1 Klick'r behavior) */}
                          {!isRunning && (
                            <>
                              {/* 2. Stop Button */}
                              <button
                                onClick={() => {
                                  setIsRunning(false);
                                  setCycleCount(0);
                                }}
                                title="Stop Execution"
                                className="w-10 h-10 rounded-full bg-[#162540]/80 text-[#93B4D8] hover:text-[#EEF5FF] hover:bg-[#1E3557] flex items-center justify-center transition-all"
                              >
                                <Square className="w-4 h-4 fill-current" />
                              </button>

                              {/* 3. Show Actions Submenu */}
                              <button
                                onClick={() => setInSubmenu(true)}
                                title="Show Actions Menu"
                                className="w-10 h-10 rounded-full bg-[#162540]/80 text-[#5CC8FF] hover:bg-[#1E3557] flex items-center justify-center transition-all"
                              >
                                <Menu className="w-4 h-4" />
                              </button>

                              {/* 4. Scenario Settings */}
                              <button
                                onClick={() => setShowSettingsModal(true)}
                                title="Scenario Settings"
                                className="w-10 h-10 rounded-full bg-[#162540]/80 text-[#93B4D8] hover:text-[#EEF5FF] hover:bg-[#1E3557] flex items-center justify-center transition-all"
                              >
                                <SlidersHorizontal className="w-4 h-4" />
                              </button>
                            </>
                          )}

                          {/* 5. Move Handle */}
                          <div
                            title="Drag to Move"
                            className="w-10 h-7 rounded-full bg-[#162540]/40 text-[#93B4D8] flex items-center justify-center cursor-grab active:cursor-grabbing hover:bg-[#1E3557]"
                          >
                            <Move className="w-3.5 h-3.5" />
                          </div>
                        </div>
                      ) : (
                        /* ACTIONS SUBMENU (5-BUTTON) */
                        <div className="flex flex-col items-center p-1.5 rounded-full bg-[#111E36] border border-[#7AD7FF]/50 shadow-[0_4px_16px_rgba(0,0,0,0.6)] space-y-2 select-none animate-in fade-in zoom-in-95">
                          {/* 1. Back to Main Toolbar */}
                          <button
                            onClick={() => {
                              setIsRecording(false);
                              setInSubmenu(false);
                            }}
                            title="Back to Main Menu"
                            className="w-10 h-10 rounded-full bg-[#162540]/80 text-[#EEF5FF] hover:bg-[#1E3557] flex items-center justify-center transition-all"
                          >
                            <ArrowLeft className="w-4 h-4" />
                          </button>

                          {/* 2. Record Mode Toggle */}
                          <button
                            onClick={() => setIsRecording(!isRecording)}
                            title={isRecording ? 'Stop Recording' : 'Record Touches'}
                            className={`w-10 h-10 rounded-full flex items-center justify-center transition-all ${
                              isRecording
                                ? 'bg-red-500/20 text-red-400 border border-red-500/50 animate-pulse'
                                : 'bg-[#162540]/80 text-[#93B4D8] hover:text-[#EEF5FF] hover:bg-[#1E3557]'
                            }`}
                          >
                            <div className="w-3.5 h-3.5 rounded-full bg-current" />
                          </button>

                          {/* 3. Add Step (+) */}
                          <button
                            onClick={() => setShowAddTypeModal(true)}
                            title="Add Action"
                            className="w-10 h-10 rounded-full bg-[#162540]/80 text-[#5CC8FF] hover:bg-[#1E3557] flex items-center justify-center transition-all"
                          >
                            <Plus className="w-5 h-5" />
                          </button>

                          {/* 4. Hide Overlay Visibility Toggle */}
                          <button
                            onClick={() => setIsOverlayHidden(!isOverlayHidden)}
                            title={isOverlayHidden ? 'Show Overlays' : 'Hide Overlays'}
                            className="w-10 h-10 rounded-full bg-[#162540]/80 text-[#93B4D8] hover:text-[#5CC8FF] hover:bg-[#1E3557] flex items-center justify-center transition-all"
                          >
                            {isOverlayHidden ? <EyeOff className="w-4 h-4 text-[#5CC8FF]" /> : <Eye className="w-4 h-4" />}
                          </button>

                          {/* 5. Move Handle */}
                          <div
                            title="Drag to Move"
                            className="w-10 h-7 rounded-full bg-[#162540]/40 text-[#93B4D8] flex items-center justify-center cursor-grab active:cursor-grabbing hover:bg-[#1E3557]"
                          >
                            <Move className="w-3.5 h-3.5" />
                          </div>
                        </div>
                      )}
                    </div>

                    {/* BRIEF STEP PAGER (Bottom Floating Card in Submenu) */}
                    {inSubmenu && !isOverlayHidden && !isRecording && (
                      <div className="absolute bottom-6 left-4 right-4 z-30 p-2.5 rounded-xl bg-[#111E36] border border-[#7AD7FF]/50 shadow-2xl space-y-2 select-none animate-in fade-in slide-in-from-bottom-2">
                        {/* Title and Step Navigation */}
                        <div className="flex items-center justify-between">
                          <button
                            onClick={() => setSelectedStepIdx((i) => (i > 0 ? i - 1 : steps.length - 1))}
                            disabled={steps.length <= 1}
                            className="w-8 h-8 rounded-lg bg-[#162540] text-[#EEF5FF] flex items-center justify-center hover:bg-[#1E3557] disabled:opacity-35"
                          >
                            <ArrowLeft className="w-3.5 h-3.5" />
                          </button>

                          <div className="text-center">
                            <div className="text-xs font-bold text-[#5CC8FF]">
                              {steps.length > 0 ? `${selectedStepIdx + 1} / ${steps.length} • ${currentStep?.label}` : 'No Steps'}
                            </div>
                            <div className="text-[10px] text-[#93B4D8]">
                              {currentStep?.type === 'click' && `Click (${currentStep.x}, ${currentStep.y}) • ${currentStep.durationMs}ms`}
                              {currentStep?.type === 'swipe' && `Swipe • ${currentStep.durationMs}ms`}
                              {currentStep?.type === 'pause' && `Wait ${currentStep.durationMs}ms`}
                            </div>
                          </div>

                          <button
                            onClick={() => setSelectedStepIdx((i) => (i < steps.length - 1 ? i + 1 : 0))}
                            disabled={steps.length <= 1}
                            className="w-8 h-8 rounded-lg bg-[#162540] text-[#EEF5FF] flex items-center justify-center hover:bg-[#1E3557] disabled:opacity-35"
                          >
                            <ArrowRight className="w-3.5 h-3.5" />
                          </button>
                        </div>

                        {/* Action Buttons: Move Prev, Move Next, Try Step, Edit, Delete */}
                        {steps.length > 0 && currentStep && (
                          <div className="flex items-center justify-center space-x-1.5 pt-1 border-t border-[#1E3557]">
                            <button
                              onClick={() => {
                                if (selectedStepIdx > 0) {
                                  const next = [...steps];
                                  const item = next.splice(selectedStepIdx, 1)[0];
                                  next.splice(selectedStepIdx - 1, 0, item);
                                  setSteps(next);
                                  setSelectedStepIdx(selectedStepIdx - 1);
                                }
                              }}
                              disabled={selectedStepIdx === 0}
                              title="Move Previous"
                              className="px-2 py-1 bg-[#162540] text-[10px] text-[#93B4D8] rounded hover:bg-[#1E3557] disabled:opacity-35"
                            >
                              ◀ Move
                            </button>

                            <button
                              onClick={() => {
                                if (selectedStepIdx < steps.length - 1) {
                                  const next = [...steps];
                                  const item = next.splice(selectedStepIdx, 1)[0];
                                  next.splice(selectedStepIdx + 1, 0, item);
                                  setSteps(next);
                                  setSelectedStepIdx(selectedStepIdx + 1);
                                }
                              }}
                              disabled={selectedStepIdx === steps.length - 1}
                              title="Move Next"
                              className="px-2 py-1 bg-[#162540] text-[10px] text-[#93B4D8] rounded hover:bg-[#1E3557] disabled:opacity-35"
                            >
                              Move ▶
                            </button>

                            <button
                              onClick={() => handleTestStep(currentStep)}
                              title="Try Step (Test Dispatch)"
                              className="px-2 py-1 bg-[#5CC8FF]/20 text-[10px] font-semibold text-[#5CC8FF] border border-[#5CC8FF]/40 rounded hover:bg-[#5CC8FF]/30 flex items-center space-x-1"
                            >
                              <Play className="w-3 h-3 fill-current" />
                              <span>Try</span>
                            </button>

                            <button
                              onClick={() => setShowEditStepModal(true)}
                              title="Edit Step Values"
                              className="p-1 bg-[#162540] text-[#93B4D8] rounded hover:text-[#EEF5FF] hover:bg-[#1E3557]"
                            >
                              <Edit3 className="w-3.5 h-3.5" />
                            </button>

                            <button
                              onClick={handleDeleteCurrentStep}
                              title="Delete Step"
                              className="p-1 bg-[#162540] text-red-400 rounded hover:bg-red-500/20"
                            >
                              <Trash2 className="w-3.5 h-3.5" />
                            </button>
                          </div>
                        )}
                      </div>
                    )}
                  </div>
                </div>
              </div>

              {/* Side Controller & Inspection Panel (5 Cols) */}
              <div className="lg:col-span-5 space-y-4">
                {/* Live Status Card */}
                <div className="bg-[#0F1A2E] border border-[#1E3557] rounded-xl p-4">
                  <div className="flex items-center justify-between mb-3">
                    <span className="text-xs font-semibold uppercase tracking-wider text-[#93B4D8]">Engine Status</span>
                    <span
                      className={`px-2.5 py-0.5 text-xs font-bold rounded-full ${
                        isRunning
                          ? 'bg-emerald-500/20 text-emerald-400 border border-emerald-500/40'
                          : 'bg-[#162540] text-[#93B4D8] border border-[#1E3557]'
                      }`}
                    >
                      {isRunning ? 'RUNNING' : 'IDLE / READY'}
                    </span>
                  </div>

                  <div className="space-y-2 text-xs">
                    <div className="flex justify-between py-1 border-b border-[#1E3557]/60">
                      <span className="text-[#93B4D8]">Active Scenario</span>
                      <span className="font-semibold text-[#EEF5FF]">{scenarioName}</span>
                    </div>
                    <div className="flex justify-between py-1 border-b border-[#1E3557]/60">
                      <span className="text-[#93B4D8]">Total Steps</span>
                      <span className="font-mono text-[#5CC8FF] font-bold">{steps.length}</span>
                    </div>
                    <div className="flex justify-between py-1 border-b border-[#1E3557]/60">
                      <span className="text-[#93B4D8]">Interval (Delay)</span>
                      <span className="font-mono">{scenarioInterval} ms</span>
                    </div>
                    <div className="flex justify-between py-1 border-b border-[#1E3557]/60">
                      <span className="text-[#93B4D8]">Randomization</span>
                      <span className={randomize ? 'text-emerald-400 font-semibold' : 'text-[#93B4D8]'}>
                        {randomize ? '±5 px / ±5 ms' : 'Disabled'}
                      </span>
                    </div>
                    <div className="flex justify-between py-1">
                      <span className="text-[#93B4D8]">Completed Cycles</span>
                      <span className="font-mono text-[#79D2FF] font-bold">{cycleCount}</span>
                    </div>
                  </div>

                  <div className="mt-4 pt-3 border-t border-[#1E3557] flex items-center gap-2">
                    <button
                      onClick={() => setIsRunning(!isRunning)}
                      className={`flex-1 py-2 px-3 rounded-lg text-xs font-semibold flex items-center justify-center space-x-1.5 transition-all ${
                        isRunning
                          ? 'bg-amber-500/20 text-amber-400 border border-amber-500/40 hover:bg-amber-500/30'
                          : 'bg-[#5CC8FF] text-[#0A1120] hover:bg-[#79D2FF]'
                      }`}
                    >
                      {isRunning ? <Pause className="w-3.5 h-3.5 fill-current" /> : <Play className="w-3.5 h-3.5 fill-current" />}
                      <span>{isRunning ? 'Pause Engine' : 'Start Engine'}</span>
                    </button>
                    <button
                      onClick={() => {
                        setIsRunning(false);
                        setCycleCount(0);
                      }}
                      className="py-2 px-3 bg-[#162540] text-[#93B4D8] hover:text-[#EEF5FF] border border-[#1E3557] rounded-lg text-xs font-medium"
                    >
                      Reset
                    </button>
                  </div>
                </div>

                {/* Steps List Table */}
                <div className="bg-[#0F1A2E] border border-[#1E3557] rounded-xl p-4">
                  <div className="flex items-center justify-between mb-3">
                    <h3 className="text-xs font-semibold uppercase tracking-wider text-[#93B4D8]">Sequence Steps</h3>
                    <button
                      onClick={() => setShowAddTypeModal(true)}
                      className="text-xs text-[#5CC8FF] hover:text-[#79D2FF] flex items-center space-x-1"
                    >
                      <Plus className="w-3.5 h-3.5" />
                      <span>Add Step</span>
                    </button>
                  </div>

                  <div className="space-y-1.5 max-h-56 overflow-y-auto pr-1">
                    {steps.map((st, idx) => (
                      <div
                        key={st.id}
                        onClick={() => setSelectedStepIdx(idx)}
                        className={`p-2 rounded-lg border text-xs flex items-center justify-between cursor-pointer transition-all ${
                          selectedStepIdx === idx
                            ? 'bg-[#162540] border-[#5CC8FF]/60 text-[#EEF5FF]'
                            : 'bg-[#0A1120]/60 border-[#1E3557] text-[#93B4D8] hover:bg-[#162540]/40'
                        }`}
                      >
                        <div className="flex items-center space-x-2">
                          <span className="font-mono text-[10px] w-5 text-[#5CC8FF]">#{idx + 1}</span>
                          <div>
                            <div className="font-semibold text-[#EEF5FF]">{st.label}</div>
                            <div className="text-[10px] text-[#93B4D8]">
                              {st.type === 'click' && `Tap (${st.x}, ${st.y}) • ${st.durationMs}ms`}
                              {st.type === 'swipe' && `Swipe (${st.fromX},${st.fromY})->(${st.toX},${st.toY})`}
                              {st.type === 'pause' && `Wait ${st.durationMs}ms`}
                            </div>
                          </div>
                        </div>
                        <div className="flex items-center space-x-1">
                          <button
                            onClick={(e) => {
                              e.stopPropagation();
                              handleTestStep(st);
                            }}
                            className="p-1 rounded text-[#5CC8FF] hover:bg-[#1E3557]"
                          >
                            <Play className="w-3 h-3 fill-current" />
                          </button>
                        </div>
                      </div>
                    ))}
                  </div>
                </div>

                {/* Name-Only Editor Notice (v1.17 Spec) */}
                <div className="bg-[#0F1A2E] border border-[#1E3557] rounded-xl p-4 text-xs space-y-2">
                  <div className="font-semibold text-[#EEF5FF] flex items-center space-x-1.5">
                    <CheckCircle2 className="w-4 h-4 text-[#5CC8FF]" />
                    <span>Regular Config Screen Simplified</span>
                  </div>
                  <p className="text-[#93B4D8] leading-relaxed">
                    Per the v1.17 architecture, the scenario editor fragment in the app is streamlined to <strong>Name-only</strong> with Save & Launch buttons. All step management (add, edit, move, try, delete) and timing parameters are managed directly from this in-overlay menu!
                  </p>
                </div>
              </div>
            </div>
          </div>
        )}

        {/* TAB 2: FREEZE CORE & ONE-CLICK OPERATIONS */}
        {activeTab === 'freeze' && (
          <div className="space-y-6">
            <div className="bg-[#0F1A2E] border border-[#1E3557] rounded-xl p-4 flex flex-col md:flex-row items-start md:items-center justify-between gap-4">
              <div className="flex items-start space-x-3">
                <div className="p-2 bg-[#162540] rounded-lg border border-[#5CC8FF]/30 text-[#5CC8FF] mt-0.5">
                  <Snowflake className="w-5 h-5" />
                </div>
                <div>
                  <h2 className="text-sm font-semibold text-[#EEF5FF]">Hail Freeze Core & One-Click Operations</h2>
                  <p className="text-xs text-[#93B4D8] mt-0.5 max-w-2xl">
                    Supports 5 freezing modes: Disable, Hide, Suspend, Force Stop, and Uninstall with Shizuku, Dhizuku, Root, and Device Owner. Integrated with the AppManager Inspector.
                  </p>
                </div>
              </div>
              <div className="flex items-center space-x-2">
                <button
                  onClick={handleTrimCaches}
                  className="px-3 py-1.5 bg-[#162540] border border-[#1E3557] hover:border-[#5CC8FF]/50 text-xs text-[#EEF5FF] rounded-lg flex items-center space-x-1.5 font-medium"
                >
                  <Zap className="w-3.5 h-3.5 text-[#5CC8FF]" />
                  <span>Trim All Caches</span>
                </button>
                <button
                  onClick={handleForceStopAll}
                  className="px-3 py-1.5 bg-[#162540] border border-[#1E3557] hover:border-red-500/50 text-xs text-red-300 rounded-lg flex items-center space-x-1.5 font-medium"
                >
                  <Square className="w-3.5 h-3.5 fill-current" />
                  <span>Force Stop Background</span>
                </button>
              </div>
            </div>

            {freezeNotice && (
              <div className="p-3 rounded-lg bg-[#162540] border border-[#5CC8FF]/40 text-xs text-[#5CC8FF] flex items-center space-x-2 animate-in fade-in">
                <CheckCircle2 className="w-4 h-4" />
                <span>{freezeNotice}</span>
              </div>
            )}

            {/* Apps Grid */}
            <div className="bg-[#0F1A2E] border border-[#1E3557] rounded-xl p-4 space-y-4">
              <div className="flex items-center justify-between">
                <h3 className="text-xs font-semibold uppercase tracking-wider text-[#93B4D8]">Installed Apps</h3>
                <input
                  type="text"
                  placeholder="Filter apps..."
                  value={freezeSearch}
                  onChange={(e) => setFreezeSearch(e.target.value)}
                  className="px-3 py-1 bg-[#162540] border border-[#1E3557] rounded-md text-xs text-[#EEF5FF] focus:outline-none focus:border-[#5CC8FF] w-48"
                />
              </div>

              <div className="grid grid-cols-1 md:grid-cols-2 lg:grid-cols-3 gap-3">
                {apps
                  .filter((a) => a.name.toLowerCase().includes(freezeSearch.toLowerCase()) || a.packageName.includes(freezeSearch))
                  .map((app) => (
                    <div
                      key={app.id}
                      className={`p-3 rounded-xl border flex items-center justify-between transition-all ${
                        app.isFrozen
                          ? 'bg-[#0A1120]/70 border-[#1E3557] opacity-75'
                          : 'bg-[#162540]/60 border-[#1E3557] hover:border-[#5CC8FF]/40'
                      }`}
                    >
                      <div className="flex items-center space-x-3">
                        <div
                          className="w-10 h-10 rounded-xl flex items-center justify-center text-white font-bold text-sm shadow"
                          style={{ backgroundColor: app.iconBg }}
                        >
                          {app.name.charAt(0)}
                        </div>
                        <div>
                          <div className="font-semibold text-xs text-[#EEF5FF] flex items-center space-x-1.5">
                            <span>{app.name}</span>
                            {app.isWhitelisted && (
                              <span className="text-[9px] px-1.5 py-0.2 bg-emerald-500/20 text-emerald-400 border border-emerald-500/30 rounded">
                                Whitelist
                              </span>
                            )}
                          </div>
                          <div className="text-[10px] text-[#93B4D8] font-mono">{app.packageName}</div>
                          <div className="text-[10px] text-[#93B4D8] mt-0.5">Cache: {app.cacheSizeMb} MB</div>
                        </div>
                      </div>

                      <button
                        onClick={() => handleToggleFreeze(app.id)}
                        className={`px-3 py-1.5 rounded-lg text-xs font-semibold flex items-center space-x-1 transition-all ${
                          app.isFrozen
                            ? 'bg-[#5CC8FF]/20 text-[#5CC8FF] border border-[#5CC8FF]/50 hover:bg-[#5CC8FF]/30'
                            : 'bg-red-500/20 text-red-400 border border-red-500/40 hover:bg-red-500/30'
                        }`}
                      >
                        <Snowflake className="w-3.5 h-3.5" />
                        <span>{app.isFrozen ? 'Unfreeze' : 'Freeze'}</span>
                      </button>
                    </div>
                  ))}
              </div>
            </div>
          </div>
        )}

        {/* TAB 3: VIVO/OPPO OEM GATE HANDLING (THE BUG FIX) */}
        {activeTab === 'oem' && (
          <div className="space-y-6">
            <div className="bg-[#0F1A2E] border border-[#1E3557] rounded-xl p-5 space-y-4">
              <div className="flex items-start space-x-3">
                <div className="p-2 bg-[#162540] rounded-lg border border-amber-500/30 text-amber-400 mt-0.5">
                  <AlertTriangle className="w-5 h-5" />
                </div>
                <div>
                  <h2 className="text-sm font-semibold text-[#EEF5FF]">
                    Root Cause Diagnosis & Resolution: Vivo Y20 & OPPO CPH2185
                  </h2>
                  <p className="text-xs text-[#93B4D8] mt-1 max-w-3xl leading-relaxed">
                    On Vivo (Funtouch OS) and OPPO/Realme (ColorOS), system settings often report{' '}
                    <code className="text-[#5CC8FF] font-mono">Settings.canDrawOverlays(context) == true</code>, yet the vendor-specific
                    floating window switch in Security Center secretly blocks{' '}
                    <code className="text-[#5CC8FF] font-mono">TYPE_APPLICATION_OVERLAY</code>. In v1.16, window attachment threw an
                    unhandled exception inside a silent <code className="text-[#5CC8FF] font-mono">runCatching</code> block, causing the
                    service to run without displaying any controls.
                  </p>
                </div>
              </div>

              {/* Resolution architecture grid */}
              <div className="grid grid-cols-1 md:grid-cols-3 gap-4 pt-2">
                <div className="p-3.5 rounded-lg bg-[#162540] border border-[#1E3557] space-y-1.5">
                  <span className="text-xs font-semibold text-[#5CC8FF]">1. Tri-Layer Pre-Check</span>
                  <p className="text-[11px] text-[#93B4D8] leading-normal">
                    Queries <code className="text-[#EEF5FF]">Settings.canDrawOverlays</code> + <code className="text-[#EEF5FF]">AppOpsManager.OPSTR_SYSTEM_ALERT_WINDOW</code> + Vivo&apos;s <code className="text-[#EEF5FF]">float_window_apps</code> content provider.
                  </p>
                </div>
                <div className="p-3.5 rounded-lg bg-[#162540] border border-[#1E3557] space-y-1.5">
                  <span className="text-xs font-semibold text-[#5CC8FF]">2. Boolean Return & Toast</span>
                  <p className="text-[11px] text-[#93B4D8] leading-normal">
                    <code className="text-[#EEF5FF]">showControls()</code> returns a clean <code className="text-[#EEF5FF]">Boolean</code>. On failure, the service emits a user toast and terminates cleanly without leaking resources.
                  </p>
                </div>
                <div className="p-3.5 rounded-lg bg-[#162540] border border-[#1E3557] space-y-1.5">
                  <span className="text-xs font-semibold text-[#5CC8FF]">3. Deep-Link Settings Intent</span>
                  <p className="text-[11px] text-[#93B4D8] leading-normal">
                    Directly opens <code className="text-[#EEF5FF]">SoftPermissionDetailActivity</code> (Vivo) or <code className="text-[#EEF5FF]">FloatWindowListActivity</code> (ColorOS/Oppo) so users can enable the permission in 1 tap.
                  </p>
                </div>
              </div>
            </div>

            {/* Permission Checklist Simulator */}
            <div className="bg-[#0F1A2E] border border-[#1E3557] rounded-xl p-5 space-y-4">
              <h3 className="text-xs font-semibold uppercase tracking-wider text-[#93B4D8]">
                Auto Clicker Permission Verification Matrix
              </h3>

              <div className="space-y-3">
                {[
                  {
                    name: 'Accessibility Service (AutoClickAccessibilityService)',
                    status: 'Granted',
                    role: 'Required for Main-thread dispatchGesture (tap, multi-point swipe, continuations)',
                    type: 'mandatory'
                  },
                  {
                    name: 'Display Over Other Apps (SYSTEM_ALERT_WINDOW)',
                    status: 'Granted',
                    role: 'Required for floating toolbar & HUD canvas',
                    type: 'mandatory'
                  },
                  {
                    name: 'OEM Floating Window Gate (Vivo / OPPO ColorOS)',
                    status: 'Verified (Tri-Layer Guard)',
                    role: 'Protects against silent OEM permission drop on Android 10/11',
                    type: 'mandatory'
                  },
                  {
                    name: 'MediaProjection Screen Capture',
                    status: 'Optional (Smart Mode only)',
                    role: 'Used for coarse-to-fine ZNCC BitmapTemplateMatcher; not needed for Simple Mode',
                    type: 'optional'
                  },
                  {
                    name: 'Post Notifications (POST_NOTIFICATIONS)',
                    status: 'Granted (Foreground Service Notification)',
                    role: 'Keeps foreground service alive with Play / Pause / Stop quick actions',
                    type: 'system'
                  }
                ].map((perm, i) => (
                  <div key={i} className="p-3 rounded-lg bg-[#162540]/60 border border-[#1E3557] flex items-center justify-between">
                    <div>
                      <div className="text-xs font-semibold text-[#EEF5FF]">{perm.name}</div>
                      <div className="text-[10px] text-[#93B4D8] mt-0.5">{perm.role}</div>
                    </div>
                    <span className="px-2.5 py-1 text-[10px] font-semibold rounded bg-emerald-500/20 text-emerald-400 border border-emerald-500/30">
                      {perm.status}
                    </span>
                  </div>
                ))}
              </div>
            </div>
          </div>
        )}

        {/* TAB 4: BUILD PIPELINE & RELEASE NOTES */}
        {activeTab === 'build' && (
          <div className="space-y-6">
            <div className="bg-[#0F1A2E] border border-[#1E3557] rounded-xl p-5 space-y-4">
              <div className="flex items-start space-x-3">
                <div className="p-2 bg-[#162540] rounded-lg border border-[#5CC8FF]/30 text-[#5CC8FF] mt-0.5">
                  <Terminal className="w-5 h-5" />
                </div>
                <div>
                  <h2 className="text-sm font-semibold text-[#EEF5FF]">Release Artifacts & GitHub Actions Pipeline</h2>
                  <p className="text-xs text-[#93B4D8] mt-1 max-w-2xl leading-relaxed">
                    Sanctum Tower compiles strictly via GitHub Actions release workflows (Shrinking, R8, Keystore signing) to produce the standalone release APK without running local Gradle in AI Studio.
                  </p>
                </div>
              </div>

              <div className="grid grid-cols-1 md:grid-cols-2 gap-4 pt-2">
                <div className="p-4 rounded-xl bg-[#0A1120] border border-[#1E3557] space-y-2 font-mono text-xs">
                  <div className="text-[#5CC8FF] font-semibold">// app/build.gradle.kts (Verified)</div>
                  <div className="text-[#93B4D8]">namespace = <span className="text-[#EEF5FF]">&quot;com.sanctum.tower&quot;</span></div>
                  <div className="text-[#93B4D8]">applicationId = <span className="text-[#EEF5FF]">&quot;com.sanctum.tower&quot;</span></div>
                  <div className="text-[#93B4D8]">versionCode = <span className="text-[#EEF5FF]">33</span></div>
                  <div className="text-[#93B4D8]">versionName = <span className="text-[#EEF5FF]">&quot;1.32&quot;</span></div>
                  <div className="text-[#93B4D8]">minSdk = <span className="text-[#EEF5FF]">23</span></div>
                  <div className="text-[#93B4D8]">targetSdk = <span className="text-[#EEF5FF]">36</span></div>
                  <div className="text-[#93B4D8]">outputFileName = <span className="text-emerald-400">&quot;SanctumTower-v1.32.apk&quot;</span></div>
                </div>

                <div className="p-4 rounded-xl bg-[#0A1120] border border-[#1E3557] space-y-2 font-mono text-xs">
                  <div className="text-[#5CC8FF] font-semibold">// Security &amp; Privacy Guardrails</div>
                  <div className="text-emerald-400 flex items-center space-x-1.5">
                    <CheckCircle2 className="w-3.5 h-3.5" />
                    <span>applicationId: Restored to com.sanctum.tower</span>
                  </div>
                  <div className="text-emerald-400 flex items-center space-x-1.5">
                    <CheckCircle2 className="w-3.5 h-3.5" />
                    <span>In-Process DNS Evaluation: Real rule engine match</span>
                  </div>
                  <div className="text-emerald-400 flex items-center space-x-1.5">
                    <CheckCircle2 className="w-3.5 h-3.5" />
                    <span>With-Tunnel Shield: Kernel 4.19 In-Tunnel Resolver</span>
                  </div>
                  <div className="text-emerald-400 flex items-center space-x-1.5">
                    <CheckCircle2 className="w-3.5 h-3.5" />
                    <span>DNS Leak Test: Verified inside encrypted WireGuard tunnel</span>
                  </div>
                </div>
              </div>
            </div>

            {/* Version Changelog */}
            <div className="bg-[#0F1A2E] border border-[#1E3557] rounded-xl p-5 space-y-3">
              <h3 className="text-xs font-semibold uppercase tracking-wider text-[#93B4D8]">Changelog Summary</h3>
              <div className="space-y-3 text-xs">
                <div className="border-l-2 border-[#5CC8FF] pl-3 space-y-1">
                  <div className="font-semibold text-[#EEF5FF]">v1.32 — In-Process DNS Test, Kernel 4.19 Bridge Diagnostics, Leak Test &amp; Domain Counts</div>
                  <p className="text-[#93B4D8]">
                    Restored applicationId to com.sanctum.tower. Fixed DNS blocking test to evaluate via real in-process engine (BlocklistManager + LocalDnsProxy wire codec) with exact match reasons. Diagnosed Kernel 4.19 ioctl ENOTTY socketpair failure and activated seamless in-tunnel DNS filtering (AdGuard / Proton NetShield). Added live DNS leak test and domain count breakdown on Diagnostics card.
                  </p>
                </div>
                <div className="border-l-2 border-[#1E3557] pl-3 space-y-1">
                  <div className="font-semibold text-[#93B4D8]">v1.31 — Mirage Shield Core (On-Device DNS Blocker)</div>
                  <p className="text-[#93B4D8]">
                    Integrated Mirage Shield local DNS filter with 4 modes, Hagezi/AdGuard/StevenBlack lists, and NXDOMAIN blocking.
                  </p>
                </div>
                <div className="border-l-2 border-[#1E3557] pl-3 space-y-1">
                  <div className="font-semibold text-[#93B4D8]">v1.30 — Mirage Protocol WireGuard &amp; Certificate Architecture</div>
                  <p className="text-[#93B4D8]">
                    Integrated Proton VPN WireGuard tunnel with imported profiles and Proton Free tiers.
                  </p>
                </div>
              </div>
            </div>
          </div>
        )}
      </main>

      {/* MODAL 1: ADD ACTION TYPE (Klick'r Choice Dialog) */}
      {showAddTypeModal && (
        <div className="fixed inset-0 z-50 bg-[#050A14]/80 flex items-center justify-center p-4">
          <div className="w-full max-w-sm rounded-2xl bg-[#111E36] border border-[#7AD7FF]/50 p-4 shadow-2xl space-y-3">
            <div className="flex items-center justify-between pb-2 border-b border-[#1E3557]">
              <h3 className="text-sm font-bold text-[#EEF5FF]">Add Step</h3>
              <button onClick={() => setShowAddTypeModal(false)} className="text-[#93B4D8] hover:text-[#EEF5FF]">
                ✕
              </button>
            </div>
            <div className="space-y-1.5">
              <button
                onClick={() => handleAddStep('click')}
                className="w-full p-2.5 rounded-xl bg-[#162540] hover:bg-[#1E3557] border border-[#1E3557] text-left flex items-center space-x-3 text-xs"
              >
                <div className="p-2 rounded-lg bg-[#5CC8FF]/20 text-[#5CC8FF]">
                  <MousePointerClick className="w-4 h-4" />
                </div>
                <div>
                  <div className="font-semibold text-[#EEF5FF]">Click (Tap)</div>
                  <div className="text-[10px] text-[#93B4D8]">Tap specific screen coordinate</div>
                </div>
              </button>

              <button
                onClick={() => handleAddStep('swipe')}
                className="w-full p-2.5 rounded-xl bg-[#162540] hover:bg-[#1E3557] border border-[#1E3557] text-left flex items-center space-x-3 text-xs"
              >
                <div className="p-2 rounded-lg bg-[#79D2FF]/20 text-[#79D2FF]">
                  <Touchpad className="w-4 h-4" />
                </div>
                <div>
                  <div className="font-semibold text-[#EEF5FF]">Swipe (Drag)</div>
                  <div className="text-[10px] text-[#93B4D8]">Drag between points with duration</div>
                </div>
              </button>

              <button
                onClick={() => handleAddStep('pause')}
                className="w-full p-2.5 rounded-xl bg-[#162540] hover:bg-[#1E3557] border border-[#1E3557] text-left flex items-center space-x-3 text-xs"
              >
                <div className="p-2 rounded-lg bg-amber-500/20 text-amber-400">
                  <Timer className="w-4 h-4" />
                </div>
                <div>
                  <div className="font-semibold text-[#EEF5FF]">Wait (Pause)</div>
                  <div className="text-[10px] text-[#93B4D8]">Delay between actions</div>
                </div>
              </button>
            </div>
          </div>
        </div>
      )}

      {/* MODAL 2: EDIT STEP VALUES */}
      {showEditStepModal && currentStep && (
        <div className="fixed inset-0 z-50 bg-[#050A14]/80 flex items-center justify-center p-4">
          <div className="w-full max-w-sm rounded-2xl bg-[#111E36] border border-[#7AD7FF]/50 p-4 shadow-2xl space-y-4">
            <div className="flex items-center justify-between pb-2 border-b border-[#1E3557]">
              <h3 className="text-sm font-bold text-[#EEF5FF]">Edit Step #{selectedStepIdx + 1}</h3>
              <button onClick={() => setShowEditStepModal(false)} className="text-[#93B4D8] hover:text-[#EEF5FF]">
                ✕
              </button>
            </div>

            <div className="space-y-3 text-xs">
              <div>
                <label className="text-[11px] text-[#93B4D8] mb-1 block">Label</label>
                <input
                  type="text"
                  value={currentStep.label}
                  onChange={(e) => {
                    const next = [...steps];
                    next[selectedStepIdx].label = e.target.value;
                    setSteps(next);
                  }}
                  className="w-full px-3 py-1.5 rounded-lg bg-[#162540] border border-[#1E3557] text-[#EEF5FF] focus:outline-none focus:border-[#5CC8FF]"
                />
              </div>

              {currentStep.type === 'click' && (
                <div className="grid grid-cols-2 gap-2">
                  <div>
                    <label className="text-[11px] text-[#93B4D8] mb-1 block">X Coord</label>
                    <input
                      type="number"
                      value={currentStep.x || 0}
                      onChange={(e) => {
                        const next = [...steps];
                        next[selectedStepIdx].x = parseInt(e.target.value) || 0;
                        setSteps(next);
                      }}
                      className="w-full px-3 py-1.5 rounded-lg bg-[#162540] border border-[#1E3557] text-[#EEF5FF] focus:outline-none focus:border-[#5CC8FF]"
                    />
                  </div>
                  <div>
                    <label className="text-[11px] text-[#93B4D8] mb-1 block">Y Coord</label>
                    <input
                      type="number"
                      value={currentStep.y || 0}
                      onChange={(e) => {
                        const next = [...steps];
                        next[selectedStepIdx].y = parseInt(e.target.value) || 0;
                        setSteps(next);
                      }}
                      className="w-full px-3 py-1.5 rounded-lg bg-[#162540] border border-[#1E3557] text-[#EEF5FF] focus:outline-none focus:border-[#5CC8FF]"
                    />
                  </div>
                </div>
              )}

              <div>
                <label className="text-[11px] text-[#93B4D8] mb-1 block">Duration (ms)</label>
                <input
                  type="number"
                  value={currentStep.durationMs}
                  onChange={(e) => {
                    const next = [...steps];
                    next[selectedStepIdx].durationMs = parseInt(e.target.value) || 50;
                    setSteps(next);
                  }}
                  className="w-full px-3 py-1.5 rounded-lg bg-[#162540] border border-[#1E3557] text-[#EEF5FF] focus:outline-none focus:border-[#5CC8FF]"
                />
              </div>
            </div>

            <div className="flex justify-end space-x-2 pt-2 border-t border-[#1E3557]">
              <button
                onClick={() => setShowEditStepModal(false)}
                className="px-4 py-1.5 rounded-lg bg-[#5CC8FF] text-[#0A1120] font-semibold text-xs hover:bg-[#79D2FF]"
              >
                Save
              </button>
            </div>
          </div>
        </div>
      )}

      {/* MODAL 3: IN-OVERLAY SCENARIO SETTINGS */}
      {showSettingsModal && (
        <div className="fixed inset-0 z-50 bg-[#050A14]/80 flex items-center justify-center p-4">
          <div className="w-full max-w-sm rounded-2xl bg-[#111E36] border border-[#7AD7FF]/50 p-4 shadow-2xl space-y-4">
            <div className="flex items-center justify-between pb-2 border-b border-[#1E3557]">
              <h3 className="text-sm font-bold text-[#EEF5FF]">Scenario Settings</h3>
              <button onClick={() => setShowSettingsModal(false)} className="text-[#93B4D8] hover:text-[#EEF5FF]">
                ✕
              </button>
            </div>

            <div className="space-y-3 text-xs">
              <div>
                <label className="text-[11px] text-[#93B4D8] mb-1 block">Scenario Name</label>
                <input
                  type="text"
                  value={scenarioName}
                  onChange={(e) => setScenarioName(e.target.value)}
                  className="w-full px-3 py-1.5 rounded-lg bg-[#162540] border border-[#1E3557] text-[#EEF5FF] focus:outline-none focus:border-[#5CC8FF]"
                />
              </div>

              <div>
                <label className="text-[11px] text-[#93B4D8] mb-1 block">Interval Delay Between Cycles (ms)</label>
                <input
                  type="number"
                  value={scenarioInterval}
                  onChange={(e) => setScenarioInterval(parseInt(e.target.value) || 150)}
                  className="w-full px-3 py-1.5 rounded-lg bg-[#162540] border border-[#1E3557] text-[#EEF5FF] focus:outline-none focus:border-[#5CC8FF]"
                />
              </div>

              <div>
                <label className="text-[11px] text-[#93B4D8] mb-1 block">Repeat Count (0 = Infinite)</label>
                <input
                  type="number"
                  value={repeatCount}
                  onChange={(e) => setRepeatCount(parseInt(e.target.value) || 0)}
                  className="w-full px-3 py-1.5 rounded-lg bg-[#162540] border border-[#1E3557] text-[#EEF5FF] focus:outline-none focus:border-[#5CC8FF]"
                />
              </div>

              <div className="flex items-center justify-between py-1">
                <div>
                  <div className="font-semibold text-[#EEF5FF]">Randomize Coordinates</div>
                  <div className="text-[10px] text-[#93B4D8]">±5 px and ±5 ms per dispatch</div>
                </div>
                <input
                  type="checkbox"
                  checked={randomize}
                  onChange={(e) => setRandomize(e.target.checked)}
                  className="w-4 h-4 rounded border-[#1E3557] bg-[#162540] text-[#5CC8FF] focus:ring-0"
                />
              </div>
            </div>

            <div className="flex justify-end space-x-2 pt-2 border-t border-[#1E3557]">
              <button
                onClick={() => setShowSettingsModal(false)}
                className="px-4 py-1.5 rounded-lg bg-[#5CC8FF] text-[#0A1120] font-semibold text-xs hover:bg-[#79D2FF]"
              >
                Apply
              </button>
            </div>
          </div>
        </div>
      )}

      {/* Footer */}
      <footer className="border-t border-[#1E3557] bg-[#0A1120] py-3 px-6 text-center text-xs text-[#93B4D8]">
        Sanctum Tower v1.32 • Blue Archive Night Edition • Licensed under GNU General Public License v3.0
      </footer>
    </div>
  );
}
