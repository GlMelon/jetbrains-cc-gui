import { useEffect, useRef, useState } from 'react';
import { cancelUsageScan, newUsageScan, requestUsageReport, subscribeReport, subscribeScan } from './usageBridge';
import { iso, type Report, type ScanStatus, type Source } from './data';
import { initialFilter, saveTimeRange } from './timeRange';

export function useUsage() {
  const [filter, setFilter] = useState(() => initialFilter(iso(new Date())));
  const [status, setStatus] = useState<ScanStatus>({ phase: 'find' });
  const [report, setReport] = useState<Report>();
  const [retry, setRetry] = useState<Source>();
  const filterRef = useRef(filter);
  const request = useRef('');
  const scope = useRef<Source | undefined>(undefined);
  const reportSeq = useRef('');

  function stop() {
    if (request.current) {
      cancelUsageScan(request.current);
      request.current = '';
    }
  }
  function sync(source?: Source) {
    stop();
    scope.current = source;
    setRetry(source);
    setStatus((old) => ({ phase: 'find', updated: old.updated, sources: source ? old.sources : undefined }));
    request.current = newUsageScan(source);
  }
  function pause() {
    stop();
    setStatus((old) => ({ ...old, phase: 'paused' }));
  }

  // The report is computed on the backend: every filter change re-requests it.
  useEffect(() => {
    const previous = filterRef.current;
    if (filter.period !== previous.period || filter.from !== previous.from || filter.to !== previous.to) {
      saveTimeRange(filter);
    }
    filterRef.current = filter;
    reportSeq.current = requestUsageReport(filter);
  }, [filter]);

  useEffect(() => {
    const unsubscribeScan = subscribeScan((update) => {
      // Snapshot slices stay on the backend; the service only forwards phase progress here.
      if (!update.requestId || update.requestId !== request.current) return;
      const partial = scope.current;
      if (['done', 'error', 'busy', 'failed'].includes(update.phase)) request.current = '';
      setStatus((old) => {
        const sources = update.sources;
        return {
          phase: update.phase,
          updated: update.updated || old.updated,
          sources: partial ? { ...old.sources, ...sources } : sources,
        };
      });
    });
    const unsubscribeReport = subscribeReport((requestId, report) => {
      if (requestId !== reportSeq.current) return;
      setReport(report);
    });
    let resume = false;
    function hide() {
      if (request.current) {
        resume = true;
        pause();
      }
    }
    function visibility() {
      if (document.hidden) hide();
      else if (resume) {
        resume = false;
        sync(scope.current);
      }
    }
    window.addEventListener('pagehide', hide);
    document.addEventListener('visibilitychange', visibility);
    if (document.hidden) resume = true;
    else sync();
    return () => {
      stop();
      unsubscribeScan();
      unsubscribeReport();
      window.removeEventListener('pagehide', hide);
      document.removeEventListener('visibilitychange', visibility);
    };
  }, []);
  return { status, report, filter, setFilter, sync, pause, retry };
}
