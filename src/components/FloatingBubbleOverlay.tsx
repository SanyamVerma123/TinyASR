import React, { useEffect, useMemo, useRef, useState } from 'react';
import { VoiceInput } from '@/components/ui/voice-input';
import type { BubblePhase, DockEdge } from '../types/tinyflow';
import {
  clampYRatio,
  COLLAPSED_ORB_SIZE,
  computeBubbleGlassTokens,
  computeSnapEdge,
  EDGE_INSET_PX,
} from '../utils/dictationEngine';

interface BubbleVisualProps {
  phase: BubblePhase;
  starting?: boolean;
  processingLabel?: string;
  transparency: number;
  dockEdge: DockEdge;
  elapsedSec: number;
  onTap: () => void;
  ariaLabel?: string;
  testId?: string;
}

/**
 * Wraps the integrated @molecule-lab-rushil VoiceInput component in TinyFlow's
 * borderless white frosted glassmorphism tokens (driven by Bubble Transparency 0-75%).
 */
export const FrostedGlassBubbleButton: React.FC<BubbleVisualProps> = ({
  phase,
  starting = false,
  processingLabel,
  transparency,
  dockEdge,
  elapsedSec,
  onTap,
  ariaLabel,
  testId,
}) => {
  const glass = useMemo(() => computeBubbleGlassTokens(transparency), [transparency]);

  const glassStyle: React.CSSProperties = {
    background: `linear-gradient(155deg, rgba(255,255,255,${glass.topAlpha}) 0%, rgba(248,251,255,${glass.bottomAlpha}) 100%)`,
    backdropFilter: `blur(${glass.blurPx}px) saturate(165%)`,
    WebkitBackdropFilter: `blur(${glass.blurPx}px) saturate(165%)`,
    boxShadow: `
      inset 0 1.5px 2px rgba(255, 255, 255, ${glass.rimAlpha}),
      inset 0 -1px 1px rgba(255, 255, 255, ${Math.max(0.25, glass.sheenAlpha * 0.5)}),
      0 0 0 1px rgba(255, 255, 255, ${glass.rimAlpha}),
      0 16px 34px -10px rgba(15, 23, 42, 0.14),
      0 6px 16px -4px rgba(56, 189, 248, 0.18)
    `,
  };

  return (
    <VoiceInput
      listening={phase === 'listening'}
      processing={phase === 'processing'}
      starting={starting}
      processingLabel={processingLabel}
      elapsedSeconds={elapsedSec}
      dockEdge={dockEdge}
      glassStyle={glassStyle}
      sheenAlpha={glass.sheenAlpha}
      onTap={onTap}
      testId={testId}
      phaseAttr={phase}
      ariaLabel={ariaLabel}
    />
  );
};

interface LiveOverlayProps {
  visible: boolean;
  phase: BubblePhase;
  starting?: boolean;
  processingLabel?: string;
  transparency: number;
  dockEdge: DockEdge;
  yRatio: number;
  elapsedSec: number;
  onTapBubble: () => void;
  onCommitPosition: (edge: DockEdge, yRatio: number) => void;
}

/**
 * Live FloatingBubbleService overlay anchored to Left or Right viewport edge.
 * - Strictly snaps to Left or Right edge in 180ms
 * - Anchors `right: 14px` when right-docked so VoiceInput expands leftward cleanly without clipping
 */
export const LiveFloatingBubbleOverlay: React.FC<LiveOverlayProps> = ({
  visible,
  phase,
  starting = false,
  processingLabel = 'TinyASR refining…',
  transparency,
  dockEdge,
  yRatio,
  elapsedSec,
  onTapBubble,
  onCommitPosition,
}) => {
  const [viewport, setViewport] = useState(() => ({
    width: typeof window !== 'undefined' ? window.innerWidth : 1440,
    height: typeof window !== 'undefined' ? window.innerHeight : 900,
  }));
  const [dragCoords, setDragCoords] = useState<{ left: number; top: number } | null>(null);
  const dragCoordsRef = useRef<{ left: number; top: number } | null>(null);
  const suppressNextClickRef = useRef(false);
  const overlayRef = useRef<HTMLDivElement | null>(null);

  useEffect(() => {
    const onResize = () => {
      setViewport({ width: window.innerWidth, height: window.innerHeight });
    };
    window.addEventListener('resize', onResize);
    return () => window.removeEventListener('resize', onResize);
  }, []);

  if (!visible) return null;

  const restingTop = Math.round(
    clampYRatio(yRatio) * Math.max(240, viewport.height - COLLAPSED_ORB_SIZE - 40)
  );
  const activeTop = dragCoords ? dragCoords.top : restingTop;

  const handlePointerDown = (e: React.PointerEvent<HTMLDivElement>) => {
    if (e.button !== 0 && e.pointerType === 'mouse') return;
    const rect = overlayRef.current?.getBoundingClientRect();
    const origLeft = rect
      ? rect.left
      : dockEdge === 'left'
        ? EDGE_INSET_PX
        : viewport.width - EDGE_INSET_PX - COLLAPSED_ORB_SIZE;
    const bubbleWidth = rect ? rect.width : COLLAPSED_ORB_SIZE;
    const pointerId = e.pointerId;
    const startX = e.clientX;
    const startY = e.clientY;
    const origTop = activeTop;
    let moved = false;

    const onMove = (moveEvent: PointerEvent) => {
      if (moveEvent.pointerId !== pointerId) return;
      const dx = moveEvent.clientX - startX;
      const dy = moveEvent.clientY - startY;
      if (!moved && Math.hypot(dx, dy) >= 6) {
        moved = true;
      }
      if (moved) {
        const next = {
          left: Math.max(
            EDGE_INSET_PX,
            Math.min(viewport.width - bubbleWidth - EDGE_INSET_PX, origLeft + dx)
          ),
          top: Math.max(
            72,
            Math.min(viewport.height - COLLAPSED_ORB_SIZE - 84, origTop + dy)
          ),
        };
        dragCoordsRef.current = next;
        setDragCoords(next);
      }
    };

    const onUp = (upEvent: PointerEvent) => {
      if (upEvent.pointerId !== pointerId) return;
      window.removeEventListener('pointermove', onMove);
      window.removeEventListener('pointerup', onUp);
      window.removeEventListener('pointercancel', onUp);

      const finalCoords = dragCoordsRef.current;
      dragCoordsRef.current = null;
      if (moved && finalCoords) {
        suppressNextClickRef.current = true;
        const centerX = finalCoords.left + bubbleWidth / 2;
        const snappedEdge = computeSnapEdge(centerX, viewport.width);
        const nextYRatio = clampYRatio(
          finalCoords.top / Math.max(240, viewport.height - COLLAPSED_ORB_SIZE - 40)
        );
        setDragCoords(null);
        onCommitPosition(snappedEdge, nextYRatio);
        window.setTimeout(() => {
          suppressNextClickRef.current = false;
        }, 60);
      } else {
        setDragCoords(null);
      }
    };

    window.addEventListener('pointermove', onMove);
    window.addEventListener('pointerup', onUp);
    window.addEventListener('pointercancel', onUp);
  };

  const positionStyle: React.CSSProperties = dragCoords
    ? {
        position: 'fixed',
        left: `${dragCoords.left}px`,
        top: `${dragCoords.top}px`,
        zIndex: 50,
        touchAction: 'none',
      }
    : {
        position: 'fixed',
        ...(dockEdge === 'left'
          ? { left: `${EDGE_INSET_PX}px` }
          : { right: `${EDGE_INSET_PX}px` }),
        top: `${restingTop}px`,
        zIndex: 50,
        touchAction: 'none',
        transition:
          'left 180ms cubic-bezier(0.16, 1, 0.3, 1), right 180ms cubic-bezier(0.16, 1, 0.3, 1), top 180ms cubic-bezier(0.16, 1, 0.3, 1)',
      };

  return (
    <div
      ref={overlayRef}
      data-testid="live-floating-overlay"
      data-tinyflow-bubble="true"
      data-dock-edge={dockEdge}
      onMouseDown={(e) => e.preventDefault()}
      onPointerDown={handlePointerDown}
      style={positionStyle}
    >
      <FrostedGlassBubbleButton
        testId="live-floating-bubble-button"
        phase={phase}
        starting={starting}
        processingLabel={processingLabel}
        transparency={transparency}
        dockEdge={dockEdge}
        elapsedSec={elapsedSec}
        onTap={() => {
          if (suppressNextClickRef.current) return;
          onTapBubble();
        }}
        ariaLabel={
          starting
            ? 'Opening microphone'
            : phase === 'collapsed'
              ? 'Open floating bar and start voice dictation'
              : phase === 'listening'
                ? 'Stop listening and save dictation'
                : processingLabel
        }
      />
    </div>
  );
};
