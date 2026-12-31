'use client';

import React from 'react';
import { Mic } from 'lucide-react';
import { AnimatePresence, motion } from 'motion/react';
import { cn } from '@/lib/utils';

export interface VoiceInputProps {
  onStart?: () => void;
  onStop?: () => void;
  /** Controlled listening state for external orchestrators (e.g. TinyFlow Floating Bar) */
  listening?: boolean;
  /** Controlled processing state while TinyASR + AI refines the transcript */
  processing?: boolean;
  /** Controlled starting state while opening the microphone before recording begins */
  starting?: boolean;
  /** Label shown inside the expanded pill while processing (after recording stops) */
  processingLabel?: string;
  /** Controlled elapsed seconds for synced timer display */
  elapsedSeconds?: number;
  /** Controlled tap handler overriding internal toggle */
  onTap?: () => void;
  /** Dock edge aligns icon/visualizer orientation cleanly */
  dockEdge?: 'left' | 'right';
  /** Translucent frosted-white glass style tokens */
  glassStyle?: React.CSSProperties;
  /** Top specular sheen alpha (0..1) */
  sheenAlpha?: number;
  /** Optional custom accessible label */
  ariaLabel?: string;
  /** Optional test ID */
  testId?: string;
  /** Optional phase attribute for DOM inspection */
  phaseAttr?: string;
}

const BAR_PEAKS_A = [8, 13, 7, 15, 10, 16, 8, 14, 11, 15, 9, 12];
const BAR_PEAKS_B = [5, 7, 11, 6, 12, 8, 11, 6, 9, 7, 10, 5];

export function VoiceInput({
  className,
  onStart,
  onStop,
  listening: controlledListening,
  processing = false,
  starting = false,
  processingLabel = 'TinyASR refining…',
  elapsedSeconds: controlledElapsed,
  onTap,
  dockEdge = 'right',
  glassStyle,
  sheenAlpha = 0.72,
  ariaLabel,
  testId,
  phaseAttr,
}: Omit<React.ComponentProps<'div'>, 'onClick'> & VoiceInputProps) {
  const [_listening, _setListening] = React.useState<boolean>(false);
  const [_time, _setTime] = React.useState<number>(0);
  const hasMountedRef = React.useRef(false);

  const isControlled = controlledListening !== undefined;
  const isListening = isControlled ? controlledListening : _listening;
  const displayTime = controlledElapsed !== undefined ? controlledElapsed : _time;

  React.useEffect(() => {
    if (isControlled) return;
    if (!hasMountedRef.current) {
      hasMountedRef.current = true;
      return;
    }

    let intervalId: ReturnType<typeof setInterval> | undefined;
    if (_listening) {
      onStart?.();
      intervalId = setInterval(() => {
        _setTime((t) => t + 1);
      }, 1000);
    } else {
      onStop?.();
      _setTime(0);
    }

    return () => {
      if (intervalId) clearInterval(intervalId);
    };
  }, [_listening, isControlled, onStart, onStop]);

  const formatTime = (seconds: number) => {
    const mins = Math.floor(seconds / 60);
    const secs = seconds % 60;
    return `${mins.toString().padStart(2, '0')}:${secs.toString().padStart(2, '0')}`;
  };

  const onClickHandler = () => {
    if (processing || starting) return;
    if (onTap) {
      onTap();
      return;
    }
    _setListening((prev) => !prev);
  };

  const isExpanded = isListening || processing;

  return (
    <div className={cn('flex flex-col items-center justify-center', className)}>
      <motion.button
        type="button"
        data-testid={testId}
        data-phase={phaseAttr ?? (processing ? 'processing' : isListening ? 'listening' : 'collapsed')}
        data-starting={starting ? 'true' : 'false'}
        data-edge={dockEdge}
        aria-busy={starting || processing}
        aria-label={
          ariaLabel ??
          (starting
            ? 'Opening microphone'
            : processing
              ? processingLabel
              : isListening
                ? 'Stop TinyASR voice input'
                : 'Start TinyASR voice input')
        }
        onClick={onClickHandler}
        style={glassStyle}
        className={cn(
          'relative overflow-hidden flex items-center justify-center rounded-full cursor-pointer select-none focus-visible:outline-2 focus-visible:outline-sky-600 transition-[width,padding,opacity] duration-200 ease-[cubic-bezier(0.16,1,0.3,1)]',
          isExpanded ? 'h-14 px-4 w-auto' : 'h-14 w-14 p-2',
          dockEdge === 'right' && isExpanded ? 'flex-row-reverse' : 'flex-row',
          !glassStyle && 'border border-white/90 bg-white/85 shadow-lg'
        )}
      >
        {/* Top specular sheen */}
        <span
          aria-hidden="true"
          style={{
            background: `linear-gradient(180deg, rgba(255,255,255,${sheenAlpha}) 0%, rgba(255,255,255,0) 100%)`,
          }}
          className="pointer-events-none absolute inset-x-2 top-0.5 h-5 rounded-full"
        />

        {/* Core Orb / Rotating Stop Square */}
        <div
          className={cn(
            'relative z-10 h-8 w-8 items-center justify-center flex rounded-full bg-sky-500/10 text-sky-700 shrink-0',
            starting && 'animate-pulse opacity-80'
          )}
        >
          {isListening || processing ? (
            <motion.div
              className="w-3.5 h-3.5 bg-primary rounded-[4px]"
              animate={{
                rotate: [0, 180, 360],
              }}
              transition={{
                duration: processing ? 0.9 : 2,
                repeat: Number.POSITIVE_INFINITY,
                ease: 'easeInOut',
              }}
            />
          ) : (
            <Mic className="w-5 h-5" strokeWidth={2.2} />
          )}
        </div>

        <AnimatePresence mode="wait">
          {isExpanded && (
            <motion.div
              key={processing ? 'processing' : 'listening'}
              initial={{ opacity: 0, width: 0, marginLeft: 0, marginRight: 0 }}
              animate={{
                opacity: 1,
                width: 'auto',
                marginLeft: dockEdge === 'right' ? 0 : 10,
                marginRight: dockEdge === 'right' ? 10 : 0,
              }}
              exit={{ opacity: 0, width: 0, marginLeft: 0, marginRight: 0 }}
              transition={{
                duration: 0.28,
                ease: [0.16, 1, 0.3, 1],
              }}
              className="relative z-10 overflow-hidden flex gap-2.5 items-center justify-center whitespace-nowrap"
            >
              {processing ? (
                <span className="text-xs font-medium text-slate-700 px-1">
                  {processingLabel}
                </span>
              ) : (
                <>
                  {/* 12-Bar Frequency Animation */}
                  <div className="flex gap-0.5 items-center justify-center h-5" aria-hidden="true">
                    {BAR_PEAKS_A.map((peakA, i) => (
                      <motion.div
                        key={i}
                        className="w-0.5 bg-primary rounded-full"
                        initial={{ height: 3 }}
                        animate={{
                          height: isListening ? [3, peakA, BAR_PEAKS_B[i], 3] : 3,
                        }}
                        transition={{
                          duration: isListening ? 1 : 0.3,
                          repeat: isListening ? Number.POSITIVE_INFINITY : 0,
                          delay: isListening ? i * 0.05 : 0,
                          ease: 'easeInOut',
                        }}
                      />
                    ))}
                  </div>
                  {/* Timer */}
                  <div className="text-xs font-mono-tabular text-muted-foreground w-11 text-center">
                    {formatTime(displayTime)}
                  </div>
                </>
              )}
            </motion.div>
          )}
        </AnimatePresence>
      </motion.button>
    </div>
  );
}
