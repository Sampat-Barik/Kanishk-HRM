/* ==========================================================================
   Kanishk Services HRM — Generic SVG Chart Rendering Engine (Phase 2)
   Zero-dependency, high-craft SVG visualization engine supporting standardized
   backend ChartResponseDto payloads across 12 chart types:
   bar (standard + Zentra striped), stacked_bar, line, area, step, pie,
   doughnut, scatter, dot_matrix, progress_distribution, hierarchy_tree,
   and node_edge_graph.
   ========================================================================== */
(function () {
    'use strict';

    const PALETTE = ['#2563EB', '#16A34A', '#EC4899', '#C56A24', '#784019', '#111111'];
    let uidCounter = 0;

    function uid(prefix) {
        uidCounter += 1;
        return `${prefix}_${uidCounter}`;
    }

    function esc(value) {
        if (value == null) return '';
        return String(value)
            .replace(/&/g, '&amp;')
            .replace(/</g, '&lt;')
            .replace(/>/g, '&gt;')
            .replace(/"/g, '&quot;')
            .replace(/'/g, '&#39;');
    }

    /* ----------------------------------------------------------------------
       1. Formatting Utilities (INR Indian Currency, Compact Numbers, %)
       ---------------------------------------------------------------------- */
    function formatNumber(val, unit, currency) {
        if (val === null || val === undefined || Number.isNaN(Number(val))) return '—';
        const n = Number(val);
        const u = String(unit || '').toLowerCase();
        const curr = String(currency || '').toUpperCase();

        if (curr === 'INR' || u === 'inr' || u === 'currency' || u === 'rupees') {
            try {
                return new Intl.NumberFormat('en-IN', {
                    style: 'currency',
                    currency: 'INR',
                    maximumFractionDigits: Math.abs(n) >= 100 ? 0 : 2
                }).format(n);
            } catch (_) {
                return '₹' + n.toLocaleString('en-IN');
            }
        }
        if (curr && curr.length === 3) {
            try {
                return new Intl.NumberFormat('en-US', {
                    style: 'currency',
                    currency: curr,
                    maximumFractionDigits: Math.abs(n) >= 100 ? 0 : 2
                }).format(n);
            } catch (_) {
                return `${curr} ${n.toFixed(0)}`;
            }
        }
        if (u === '%' || u === 'percent' || u === 'percentage') {
            return `${Number.isInteger(n) ? n : n.toFixed(1)}%`;
        }
        if (u === 'hours' || u === 'hrs') {
            return `${Number.isInteger(n) ? n : n.toFixed(1)}h`;
        }
        if (u === 'days') {
            return `${Number.isInteger(n) ? n : n.toFixed(1)}d`;
        }
        if (Math.abs(n) >= 1000000) return `${(n / 1000000).toFixed(1)}M`;
        if (Math.abs(n) >= 10000) return `${(n / 1000).toFixed(1)}k`;
        return Number.isInteger(n) ? n.toLocaleString('en-IN') : n.toFixed(1);
    }

    function formatCompactAxis(val, unit, currency) {
        if (val === null || val === undefined || Number.isNaN(Number(val))) return '';
        const n = Number(val);
        const curr = String(currency || '').toUpperCase();
        const u = String(unit || '').toLowerCase();
        const prefix = (curr === 'INR' || u === 'inr') ? '₹' : '';
        const suffix = (u === '%' || u === 'percent' || u === 'percentage') ? '%' : (u === 'hours' ? 'h' : '');
        if (Math.abs(n) >= 10000000 && curr === 'INR') return `${prefix}${(n / 10000000).toFixed(1)}Cr`;
        if (Math.abs(n) >= 100000 && curr === 'INR') return `${prefix}${(n / 100000).toFixed(1)}L`;
        if (Math.abs(n) >= 1000) return `${prefix}${(n / 1000).toFixed(n % 1000 === 0 ? 0 : 1)}k${suffix}`;
        return `${prefix}${Number.isInteger(n) ? n : n.toFixed(1)}${suffix}`;
    }

    function computeNiceMax(maxVal) {
        if (!Number.isFinite(maxVal) || maxVal <= 0) return 10;
        const mag = Math.pow(10, Math.floor(Math.log10(maxVal)));
        const norm = maxVal / mag;
        let nice = 1;
        if (norm <= 1.2) nice = 1.2;
        else if (norm <= 1.5) nice = 1.5;
        else if (norm <= 2) nice = 2;
        else if (norm <= 2.5) nice = 2.5;
        else if (norm <= 3) nice = 3;
        else if (norm <= 4) nice = 4;
        else if (norm <= 5) nice = 5;
        else if (norm <= 6) nice = 6;
        else if (norm <= 8) nice = 8;
        else nice = 10;
        return Math.max(1, nice * mag);
    }

    /* ----------------------------------------------------------------------
       2. Shared States (Loading, Empty, Unavailable, Error, Partial Banner)
       ---------------------------------------------------------------------- */
    function renderLoading(container, height = 220) {
        if (!container) return;
        container.setAttribute('aria-busy', 'true');
        container.innerHTML = `
            <div class="chart-state chart-state--loading" style="min-height:${height}px" role="status" aria-label="Loading visualization">
                <div class="chart-skeleton-bars" aria-hidden="true">
                    <span style="height:48%"></span>
                    <span style="height:76%"></span>
                    <span style="height:62%"></span>
                    <span style="height:88%"></span>
                    <span style="height:54%"></span>
                    <span style="height:70%"></span>
                </div>
            </div>
        `;
    }

    function renderEmpty(container, title, desc, variant = 'empty') {
        if (!container) return;
        container.removeAttribute('aria-busy');
        const iconSvg = variant === 'unavailable'
            ? '<svg width="20" height="20" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true"><circle cx="12" cy="12" r="10"></circle><line x1="12" y1="8" x2="12" y2="12"></line><line x1="12" y1="16" x2="12.01" y2="16"></line></svg>'
            : '<svg width="20" height="20" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true"><line x1="18" y1="20" x2="18" y2="10"></line><line x1="12" y1="20" x2="12" y2="4"></line><line x1="6" y1="20" x2="6" y2="14"></line></svg>';
        container.innerHTML = `
            <div class="chart-state chart-state--${esc(variant)}">
                <div class="chart-state-icon">${iconSvg}</div>
                <p class="chart-state-title">${esc(title || 'No records in selected period')}</p>
                <p class="chart-state-desc">${esc(desc || 'Adjust the date range or filters to inspect recorded data.')}</p>
            </div>
        `;
    }

    function renderError(container, message, onRetry) {
        if (!container) return;
        container.removeAttribute('aria-busy');
        const retryId = uid('chart_retry');
        container.innerHTML = `
            <div class="chart-state chart-state--error" role="alert">
                <div class="chart-state-icon">
                    <svg width="20" height="20" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true"><path d="M10.29 3.86L1.82 18a2 2 0 0 0 1.71 3h16.94a2 2 0 0 0 1.71-3L13.71 3.86a2 2 0 0 0-3.42 0z"></path><line x1="12" y1="9" x2="12" y2="13"></line><line x1="12" y1="17" x2="12.01" y2="17"></line></svg>
                </div>
                <p class="chart-state-title">Unable to load chart</p>
                <p class="chart-state-desc">${esc(message || 'An unexpected error occurred while fetching analytics.')}</p>
                ${onRetry ? `<button type="button" id="${retryId}" class="btn btn--outline btn--sm">Retry</button>` : ''}
            </div>
        `;
        if (onRetry) {
            container.querySelector(`#${retryId}`)?.addEventListener('click', onRetry);
        }
    }

    function attachInteractiveTooltip(root) {
        const tooltip = root.querySelector('.viz-tooltip');
        if (!tooltip) return;
        const targets = root.querySelectorAll('[data-tip-title]');
        targets.forEach(el => {
            const show = () => {
                const title = el.getAttribute('data-tip-title') || '';
                const value = el.getAttribute('data-tip-value') || '';
                const meta = el.getAttribute('data-tip-meta') || '';
                tooltip.innerHTML = `
                    <span class="viz-tooltip-val">${esc(value)}</span>
                    ${title ? `<span class="viz-tooltip-sep" aria-hidden="true">|</span><span class="viz-tooltip-lbl">${esc(title)}</span>` : ''}
                    ${meta ? `<span class="viz-tooltip-sep" aria-hidden="true">|</span><span class="viz-tooltip-meta">${esc(meta)}</span>` : ''}
                `;
                tooltip.classList.add('is-visible');
                const rootRect = root.getBoundingClientRect();
                const elRect = el.getBoundingClientRect();
                const cx = (elRect.left - rootRect.left) + (elRect.width / 2);
                const cy = (elRect.top - rootRect.top);
                const tipW = tooltip.offsetWidth || 160;
                const clampedX = Math.max(tipW / 2 + 8, Math.min(rootRect.width - tipW / 2 - 8, cx));
                tooltip.style.left = `${clampedX}px`;
                tooltip.style.top = `${Math.max(8, cy - 10)}px`;
            };
            const hide = () => tooltip.classList.remove('is-visible');
            el.addEventListener('mouseenter', show);
            el.addEventListener('focus', show);
            el.addEventListener('mouseleave', hide);
            el.addEventListener('blur', hide);
        });
    }

    /* ----------------------------------------------------------------------
       3. Zentra Primary Striped Electric-Blue Column Visualization (Section 3)
       Uses real SVG <pattern> diagonal white stripes + gradient fade,
       selected solid-blue active column with pill cap, hover focus/de-emphasis,
       and compact floating tooltip pills.
       ---------------------------------------------------------------------- */
    function renderZentraBar(container, res, options = {}) {
        const labels = Array.isArray(res.labels) ? res.labels : [];
        const datasets = Array.isArray(res.datasets) ? res.datasets : [];
        const primary = datasets[0]?.data || [];
        const unit = res.unit || res.metadata?.unit || '';
        const currency = res.metadata?.currency || '';

        if (!labels.length || !primary.length) {
            renderEmpty(container, 'No workforce records in range', res.metadata?.schemaNote || 'Try widening the selected date range.');
            return;
        }

        const numeric = primary.map(v => (v == null || Number.isNaN(Number(v)) ? null : Number(v)));
        const validNums = numeric.filter(v => v !== null);
        if (!validNums.length) {
            renderEmpty(container, 'No recorded values', 'Records in this window contain no numeric measurements.');
            return;
        }

        const maxVal = computeNiceMax(Math.max(...validNums));
        const peakIdx = numeric.reduce((best, v, i) => (v !== null && (best === -1 || v > numeric[best]) ? i : best), -1);
        let activeIdx = options.activeIndex !== undefined ? options.activeIndex : peakIdx;
        if (activeIdx < 0 || activeIdx >= labels.length) activeIdx = 0;

        const W = 760;
        const H = options.height || 268;
        const padLeft = 44;
        const padRight = 14;
        const padTop = 64;
        const padBottom = 18;
        const plotW = W - padLeft - padRight;
        const plotH = H - padTop - padBottom;
        const colW = plotW / labels.length;
        const barW = Math.min(118, Math.max(24, colW * 0.78));
        const stripeId = uid('z_stripe');
        const gradSoftId = uid('z_grad_soft');
        const gradSolidId = uid('z_grad_solid');
        const colHighlightId = uid('z_col_hl');

        const gridTicks = [0, 0.25, 0.5, 0.75, 1];
        const gridLines = gridTicks.map(t => {
            const y = padTop + plotH * (1 - t);
            const label = formatCompactAxis(maxVal * t, unit, currency);
            return `
                <line x1="${padLeft}" y1="${y.toFixed(1)}" x2="${W - padRight}" y2="${y.toFixed(1)}" class="viz-gridline" />
                <text x="${padLeft - 8}" y="${(y + 3.5).toFixed(1)}" text-anchor="end" class="viz-axis-label">${esc(label)}</text>
            `;
        }).join('');

        const connectSequential = Boolean(options.connectSequential);
        let connectors = '';
        if (connectSequential && labels.length > 1) {
            for (let i = 0; i < labels.length - 1; i++) {
                const v1 = numeric[i];
                const v2 = numeric[i + 1];
                if (v1 === null || v2 === null) continue;
                const x1 = padLeft + colW * i + (colW + barW) / 2;
                const y1 = padTop + plotH - (v1 / maxVal) * plotH;
                const x2 = padLeft + colW * (i + 1) + (colW - barW) / 2;
                const y2 = padTop + plotH - (v2 / maxVal) * plotH;
                const yBot = padTop + plotH;
                connectors += `<polygon points="${x1.toFixed(1)},${y1.toFixed(1)} ${x2.toFixed(1)},${y2.toFixed(1)} ${x2.toFixed(1)},${yBot.toFixed(1)} ${x1.toFixed(1)},${yBot.toFixed(1)}" class="z-bar-bridge" />`;
            }
        }

        const totalSum = validNums.reduce((a, b) => a + b, 0);
        const columnsSvg = labels.map((lbl, i) => {
            const v = numeric[i];
            const xCol = padLeft + colW * i;
            const xBar = xCol + (colW - barW) / 2;
            const barH = v === null ? 0 : Math.max(v > 0 ? 10 : 2, (v / maxVal) * plotH);
            const yBar = padTop + plotH - barH;
            const isActive = i === activeIdx;
            const sharePct = (v !== null && totalSum > 0) ? Math.round((v / totalSum) * 100) : null;
            const prev = i > 0 ? numeric[i - 1] : null;
            const deltaMeta = (connectSequential && prev && prev > 0 && v !== null)
                ? `Retention: ${Math.round((v / prev) * 100)}%`
                : (sharePct !== null ? `Share: ${sharePct}%` : (datasets[0]?.label || ''));
            const formattedVal = v === null ? 'No data' : formatNumber(v, unit, currency);
            const shortLbl = String(lbl).length > 16 ? String(lbl).slice(0, 15) + '…' : String(lbl);

            return `
                <g class="z-col-group ${isActive ? 'is-active' : ''}" data-col-idx="${i}" tabindex="0" role="button"
                   aria-label="${esc(lbl)}: ${esc(formattedVal)}${deltaMeta ? ', ' + esc(deltaMeta) : ''}"
                   data-tip-title="${esc(lbl)}" data-tip-value="${esc(formattedVal)}" data-tip-meta="${esc(deltaMeta)}">
                    <rect x="${xCol.toFixed(1)}" y="4" width="${colW.toFixed(1)}" height="${(H - padBottom - 4).toFixed(1)}" rx="10"
                          class="z-col-bg" fill="url(#${colHighlightId})" />
                    ${i > 0 ? `<line x1="${xCol.toFixed(1)}" y1="8" x2="${xCol.toFixed(1)}" y2="${(H - padBottom).toFixed(1)}" class="z-col-divider" />` : ''}
                    <text x="${(xBar + 2).toFixed(1)}" y="21" class="z-col-kicker">${esc(shortLbl)}</text>
                    <text x="${(xBar + 2).toFixed(1)}" y="44" class="z-col-metric">${esc(formattedVal)}</text>
                    ${v !== null ? `
                        <rect x="${(xBar + barW * 0.34).toFixed(1)}" y="${Math.max(padTop - 8, yBar - 9).toFixed(1)}"
                              width="${Math.max(16, barW * 0.32).toFixed(1)}" height="3.5" rx="2" class="z-col-cap" />
                        <rect x="${xBar.toFixed(1)}" y="${yBar.toFixed(1)}" width="${barW.toFixed(1)}" height="${barH.toFixed(1)}"
                              rx="6" class="z-col-rect-base" fill="url(#${isActive ? gradSolidId : gradSoftId})" />
                        <rect x="${xBar.toFixed(1)}" y="${yBar.toFixed(1)}" width="${barW.toFixed(1)}" height="${barH.toFixed(1)}"
                              rx="6" class="z-col-rect-stripe" fill="url(#${stripeId})" />
                    ` : ''}
                </g>
            `;
        }).join('');

        container.removeAttribute('aria-busy');
        container.innerHTML = `
            <div class="viz-stage viz-stage--zentra">
                <div class="viz-tooltip" role="tooltip" aria-hidden="true"></div>
                <svg class="viz-svg viz-svg--animate" viewBox="0 0 ${W} ${H}" preserveAspectRatio="xMidYMid meet" role="img"
                     aria-label="${esc(res.title || 'Workforce Analytics')}: ${labels.map((l, i) => `${l} ${formatNumber(numeric[i], unit, currency)}`).join(', ')}">
                    <defs>
                        <linearGradient id="${gradSoftId}" x1="0" y1="0" x2="0" y2="1">
                            <stop offset="0%" stop-color="#2563EB" stop-opacity="0.92" />
                            <stop offset="68%" stop-color="#3B82F6" stop-opacity="0.62" />
                            <stop offset="100%" stop-color="#93C5FD" stop-opacity="0.16" />
                        </linearGradient>
                        <linearGradient id="${gradSolidId}" x1="0" y1="0" x2="0" y2="1">
                            <stop offset="0%" stop-color="#1D4ED8" stop-opacity="1" />
                            <stop offset="58%" stop-color="#2563EB" stop-opacity="0.96" />
                            <stop offset="100%" stop-color="#60A5FA" stop-opacity="0.82" />
                        </linearGradient>
                        <linearGradient id="${colHighlightId}" x1="0" y1="0" x2="0" y2="1">
                            <stop offset="0%" stop-color="#EFF6FF" stop-opacity="0.95" />
                            <stop offset="100%" stop-color="#DBEAFE" stop-opacity="0.22" />
                        </linearGradient>
                        <pattern id="${stripeId}" width="8" height="8" patternUnits="userSpaceOnUse" patternTransform="rotate(-45)">
                            <line x1="0" y1="0" x2="0" y2="8" stroke="#FFFFFF" stroke-opacity="0.34" stroke-width="2.2" />
                        </pattern>
                    </defs>
                    ${gridLines}
                    ${connectors}
                    ${columnsSvg}
                </svg>
                ${res.metadata?.schemaNote && res.metadata?.dataAvailability === 'PARTIAL'
                    ? `<p class="viz-schema-note">${esc(res.metadata.schemaNote)}</p>` : ''}
            </div>
        `;

        const stage = container.querySelector('.viz-stage');
        const colGroups = stage.querySelectorAll('.z-col-group');
        const setActive = (idx) => {
            colGroups.forEach(g => {
                const isAct = Number(g.getAttribute('data-col-idx')) === idx;
                g.classList.toggle('is-active', isAct);
                const base = g.querySelector('.z-col-rect-base');
                if (base) base.setAttribute('fill', `url(#${isAct ? gradSolidId : gradSoftId})`);
            });
        };
        colGroups.forEach(g => {
            const idx = Number(g.getAttribute('data-col-idx'));
            g.addEventListener('mouseenter', () => {
                stage.classList.add('is-hovering');
                setActive(idx);
            });
            g.addEventListener('click', () => setActive(idx));
            g.addEventListener('focus', () => setActive(idx));
        });
        stage.addEventListener('mouseleave', () => {
            stage.classList.remove('is-hovering');
            setActive(activeIdx);
        });
        attachInteractiveTooltip(stage);
    }

    /* ----------------------------------------------------------------------
       4. Standard Bar & Stacked Bar Chart (Multi-Series)
       ---------------------------------------------------------------------- */
    function renderBarChart(container, res, options = {}) {
        const isStacked = (options.chartType || res.chartType) === 'stacked_bar';
        const labels = Array.isArray(res.labels) ? res.labels : [];
        const datasets = Array.isArray(res.datasets) ? res.datasets : [];
        const unit = res.unit || res.metadata?.unit || '';
        const currency = res.metadata?.currency || '';

        if (!labels.length || !datasets.length) {
            renderEmpty(container, 'No data in selected period', res.metadata?.schemaNote);
            return;
        }

        let maxVal = 0;
        if (isStacked) {
            labels.forEach((_, i) => {
                const sum = datasets.reduce((acc, ds) => acc + (Number(ds.data?.[i]) || 0), 0);
                if (sum > maxVal) maxVal = sum;
            });
        } else {
            datasets.forEach(ds => (ds.data || []).forEach(v => {
                if (v !== null && v !== undefined && Number(v) > maxVal) maxVal = Number(v);
            }));
        }
        const niceMax = computeNiceMax(maxVal);

        const W = 640;
        const H = options.height || 236;
        const padLeft = 48;
        const padRight = 14;
        const padTop = 18;
        const padBottom = 34;
        const plotW = W - padLeft - padRight;
        const plotH = H - padTop - padBottom;
        const groupW = plotW / labels.length;
        const stripeId = uid('bar_stripe');

        const gridLines = [0, 0.25, 0.5, 0.75, 1].map(t => {
            const y = padTop + plotH * (1 - t);
            return `
                <line x1="${padLeft}" y1="${y.toFixed(1)}" x2="${W - padRight}" y2="${y.toFixed(1)}" class="viz-gridline" />
                <text x="${padLeft - 8}" y="${(y + 3.5).toFixed(1)}" text-anchor="end" class="viz-axis-label">${esc(formatCompactAxis(niceMax * t, unit, currency))}</text>
            `;
        }).join('');

        const bars = labels.map((lbl, i) => {
            const gx = padLeft + i * groupW;
            const labelSkip = labels.length > 9 ? Math.ceil(labels.length / 7) : 1;
            const showLbl = i % labelSkip === 0 || i === labels.length - 1;
            const shortLbl = String(lbl).length > 11 ? String(lbl).slice(0, 10) + '…' : String(lbl);
            let rects = '';

            if (isStacked) {
                const bw = Math.min(44, Math.max(12, groupW * 0.56));
                const bx = gx + (groupW - bw) / 2;
                let runningH = 0;
                datasets.forEach((ds, dIdx) => {
                    const val = ds.data?.[i];
                    if (val === null || val === undefined || Number(val) <= 0) return;
                    const h = (Number(val) / niceMax) * plotH;
                    const y = padTop + plotH - runningH - h;
                    runningH += h;
                    const color = PALETTE[dIdx % PALETTE.length];
                    rects += `
                        <rect x="${bx.toFixed(1)}" y="${y.toFixed(1)}" width="${bw.toFixed(1)}" height="${Math.max(2, h).toFixed(1)}"
                              rx="4" fill="${color}" class="viz-bar-rect" tabindex="0"
                              data-tip-title="${esc(lbl)}" data-tip-value="${esc(formatNumber(val, ds.unit || unit, currency))}" data-tip-meta="${esc(ds.label || '')}" />
                    `;
                });
            } else {
                const seriesCount = datasets.length;
                const totalBarW = Math.min(seriesCount * 34, groupW * 0.72);
                const gap = seriesCount > 1 ? 4 : 0;
                const bw = Math.max(8, (totalBarW - gap * (seriesCount - 1)) / seriesCount);
                const startX = gx + (groupW - totalBarW) / 2;
                datasets.forEach((ds, dIdx) => {
                    const val = ds.data?.[i];
                    if (val === null || val === undefined) return;
                    const h = Math.max(Number(val) > 0 ? 4 : 1, (Number(val) / niceMax) * plotH);
                    const y = padTop + plotH - h;
                    const bx = startX + dIdx * (bw + gap);
                    const color = PALETTE[dIdx % PALETTE.length];
                    rects += `
                        <g class="viz-bar-group" tabindex="0"
                           data-tip-title="${esc(lbl)}" data-tip-value="${esc(formatNumber(val, ds.unit || unit, currency))}" data-tip-meta="${esc(ds.label || '')}">
                            <rect x="${bx.toFixed(1)}" y="${y.toFixed(1)}" width="${bw.toFixed(1)}" height="${h.toFixed(1)}" rx="5" fill="${color}" class="viz-bar-rect" />
                            ${seriesCount === 1 ? `<rect x="${bx.toFixed(1)}" y="${y.toFixed(1)}" width="${bw.toFixed(1)}" height="${h.toFixed(1)}" rx="5" fill="url(#${stripeId})" pointer-events="none" />` : ''}
                        </g>
                    `;
                });
            }

            return `
                ${rects}
                ${showLbl ? `<text x="${(gx + groupW / 2).toFixed(1)}" y="${H - 10}" text-anchor="middle" class="viz-axis-label">${esc(shortLbl)}</text>` : ''}
            `;
        }).join('');

        const legendHtml = datasets.length > 1 ? `
            <div class="viz-legend">
                ${datasets.map((ds, i) => `
                    <span class="viz-legend-item">
                        <span class="viz-legend-swatch" style="background:${PALETTE[i % PALETTE.length]}"></span>
                        <span>${esc(ds.label)}</span>
                    </span>
                `).join('')}
            </div>
        ` : '';

        container.removeAttribute('aria-busy');
        container.innerHTML = `
            <div class="viz-stage">
                <div class="viz-tooltip" role="tooltip" aria-hidden="true"></div>
                <svg class="viz-svg viz-svg--animate" viewBox="0 0 ${W} ${H}" preserveAspectRatio="xMidYMid meet" role="img" aria-label="${esc(res.title || 'Bar chart')}">
                    <defs>
                        <pattern id="${stripeId}" width="7" height="7" patternUnits="userSpaceOnUse" patternTransform="rotate(-45)">
                            <line x1="0" y1="0" x2="0" y2="7" stroke="#FFFFFF" stroke-opacity="0.22" stroke-width="1.8" />
                        </pattern>
                    </defs>
                    ${gridLines}
                    ${bars}
                </svg>
                ${legendHtml}
                ${res.metadata?.schemaNote && res.metadata?.dataAvailability === 'PARTIAL'
                    ? `<p class="viz-schema-note">${esc(res.metadata.schemaNote)}</p>` : ''}
            </div>
        `;
        attachInteractiveTooltip(container.querySelector('.viz-stage'));
    }

    /* ----------------------------------------------------------------------
       5. Step, Line & Area Charts (Includes Zentra Pink Retention Step Chart)
       Preserves null gaps cleanly without drawing misleading drops to zero.
       ---------------------------------------------------------------------- */
    function renderLineOrStepChart(container, res, options = {}) {
        const mode = options.chartType || res.chartType || 'line'; // 'step' | 'line' | 'area'
        const isStep = mode === 'step';
        const isArea = mode === 'area' || isStep;
        const labels = Array.isArray(res.labels) ? res.labels : [];
        const datasets = Array.isArray(res.datasets) ? res.datasets : [];
        const unit = res.unit || res.metadata?.unit || '';
        const currency = res.metadata?.currency || '';
        const accentColor = options.accentColor || (isStep ? '#EC4899' : '#2563EB');

        if (!labels.length || !datasets.length) {
            renderEmpty(container, 'No trend data in period', res.metadata?.schemaNote);
            return;
        }

        const allVals = [];
        datasets.forEach(ds => (ds.data || []).forEach(v => {
            if (v !== null && v !== undefined && !Number.isNaN(Number(v))) allVals.push(Number(v));
        }));
        if (!allVals.length) {
            renderEmpty(container, 'No numeric measurements in range', res.metadata?.schemaNote);
            return;
        }

        const isPct = String(unit).includes('%') || String(unit).toLowerCase().includes('percent');
        const rawMax = Math.max(...allVals);
        const niceMax = isPct ? Math.max(100, computeNiceMax(rawMax)) : computeNiceMax(rawMax);

        const W = options.width || (isStep ? 340 : 640);
        const H = options.height || (isStep ? 210 : 236);
        const padLeft = isStep ? 10 : 48;
        const padRight = 14;
        const padTop = isStep ? 34 : 20;
        const padBottom = 30;
        const plotW = W - padLeft - padRight;
        const plotH = H - padTop - padBottom;
        const baseY = padTop + plotH;

        const stripeId = uid('step_vstripe');
        const maskGradId = uid('step_fade');
        const maskId = uid('step_mask');

        const xFor = (i) => {
            if (labels.length === 1) return padLeft + plotW / 2;
            return padLeft + (i / (labels.length - 1)) * plotW;
        };
        const yFor = (v) => padTop + plotH - (Math.max(0, v) / niceMax) * plotH;

        const gridLines = isStep ? '' : [0, 0.25, 0.5, 0.75, 1].map(t => {
            const y = padTop + plotH * (1 - t);
            return `
                <line x1="${padLeft}" y1="${y.toFixed(1)}" x2="${W - padRight}" y2="${y.toFixed(1)}" class="viz-gridline" />
                <text x="${padLeft - 8}" y="${(y + 3.5).toFixed(1)}" text-anchor="end" class="viz-axis-label">${esc(formatCompactAxis(niceMax * t, unit, currency))}</text>
            `;
        }).join('');

        // Find peak for step chart floating badge
        const primaryVals = (datasets[0]?.data || []).map(v => (v == null || Number.isNaN(Number(v)) ? null : Number(v)));
        let peakIdx = -1;
        primaryVals.forEach((v, i) => {
            if (v !== null && (peakIdx === -1 || v > primaryVals[peakIdx])) peakIdx = i;
        });

        const seriesSvg = datasets.map((ds, dIdx) => {
            const color = dIdx === 0 ? accentColor : PALETTE[(dIdx + 1) % PALETTE.length];
            const data = ds.data || [];

            // Split into contiguous non-null segments (honors spanGaps: false)
            const segments = [];
            let seg = [];
            data.forEach((raw, i) => {
                if (raw === null || raw === undefined || Number.isNaN(Number(raw))) {
                    if (seg.length) { segments.push(seg); seg = []; }
                } else {
                    seg.push({ i, v: Number(raw), x: xFor(i), y: yFor(Number(raw)) });
                }
            });
            if (seg.length) segments.push(seg);

            const paths = segments.map(s => {
                if (s.length === 1) {
                    const p = s[0];
                    if (isStep) {
                        const half = Math.min(28, plotW * 0.25);
                        const dLine = `M ${(p.x - half).toFixed(1)} ${p.y.toFixed(1)} L ${(p.x + half).toFixed(1)} ${p.y.toFixed(1)}`;
                        const dArea = `${dLine} L ${(p.x + half).toFixed(1)} ${baseY.toFixed(1)} L ${(p.x - half).toFixed(1)} ${baseY.toFixed(1)} Z`;
                        return `
                            <path d="${dArea}" fill="url(#${stripeId})" mask="url(#${maskId})" />
                            <path d="${dLine}" fill="none" stroke="${color}" stroke-width="2.2" stroke-linecap="round" />
                        `;
                    }
                    return '';
                }

                let dLine = `M ${s[0].x.toFixed(1)} ${s[0].y.toFixed(1)}`;
                for (let k = 1; k < s.length; k++) {
                    const prev = s[k - 1];
                    const curr = s[k];
                    if (isStep) {
                        const midX = (prev.x + curr.x) / 2;
                        dLine += ` L ${midX.toFixed(1)} ${prev.y.toFixed(1)} L ${midX.toFixed(1)} ${curr.y.toFixed(1)} L ${curr.x.toFixed(1)} ${curr.y.toFixed(1)}`;
                    } else {
                        dLine += ` L ${curr.x.toFixed(1)} ${curr.y.toFixed(1)}`;
                    }
                }
                const last = s[s.length - 1];
                const dArea = `${dLine} L ${last.x.toFixed(1)} ${baseY.toFixed(1)} L ${s[0].x.toFixed(1)} ${baseY.toFixed(1)} Z`;

                return `
                    ${isArea && dIdx === 0 ? `<path d="${dArea}" fill="url(#${stripeId})" mask="url(#${maskId})" class="viz-area-path" />` : ''}
                    <path d="${dLine}" fill="none" stroke="${color}" stroke-width="${isStep ? '2.2' : '2.4'}" stroke-linecap="round" stroke-linejoin="round" class="viz-line-path" />
                `;
            }).join('');

            const dots = data.map((raw, i) => {
                if (raw === null || raw === undefined || Number.isNaN(Number(raw))) return '';
                const cx = xFor(i);
                const cy = yFor(Number(raw));
                const isPeak = isStep && dIdx === 0 && i === peakIdx;
                return `
                    <circle cx="${cx.toFixed(1)}" cy="${cy.toFixed(1)}" r="${isPeak ? 4.5 : 3.5}"
                            fill="${isPeak ? color : 'var(--bg-elevated)'}" stroke="${color}" stroke-width="2"
                            class="viz-point ${isPeak ? 'viz-point--peak' : ''}" tabindex="0"
                            data-tip-title="${esc(labels[i])}" data-tip-value="${esc(formatNumber(raw, ds.unit || unit, currency))}" data-tip-meta="${esc(ds.label || '')}" />
                `;
            }).join('');

            return paths + dots;
        }).join('');

        const labelSkip = labels.length > 6 ? Math.ceil(labels.length / 6) : 1;
        const xAxisLabels = labels.map((lbl, i) => {
            if (i % labelSkip !== 0 && i !== labels.length - 1) return '';
            const shortLbl = String(lbl).length > 8 ? String(lbl).slice(0, 7) : String(lbl);
            return `<text x="${xFor(i).toFixed(1)}" y="${H - 8}" text-anchor="middle" class="viz-axis-label">${esc(shortLbl)}</text>`;
        }).join('');

        const peakPillHtml = (isStep && peakIdx >= 0) ? `
            <div class="viz-step-peak-pill" style="left:${Math.min(82, Math.max(18, (xFor(peakIdx) / W) * 100)).toFixed(1)}%">
                ${esc(formatNumber(primaryVals[peakIdx], unit, currency))}
            </div>
        ` : '';

        const legendHtml = datasets.length > 1 ? `
            <div class="viz-legend">
                ${datasets.map((ds, i) => `
                    <span class="viz-legend-item">
                        <span class="viz-legend-swatch" style="background:${i === 0 ? accentColor : PALETTE[(i + 1) % PALETTE.length]}"></span>
                        <span>${esc(ds.label)}</span>
                    </span>
                `).join('')}
            </div>
        ` : '';

        container.removeAttribute('aria-busy');
        container.innerHTML = `
            <div class="viz-stage ${isStep ? 'viz-stage--step' : ''}">
                <div class="viz-tooltip" role="tooltip" aria-hidden="true"></div>
                ${peakPillHtml}
                <svg class="viz-svg viz-svg--animate" viewBox="0 0 ${W} ${H}" preserveAspectRatio="xMidYMid meet" role="img" aria-label="${esc(res.title || 'Trend chart')}">
                    <defs>
                        <pattern id="${stripeId}" width="5" height="8" patternUnits="userSpaceOnUse">
                            <rect x="0" y="0" width="2.4" height="8" fill="${accentColor}" fill-opacity="0.28" />
                        </pattern>
                        <linearGradient id="${maskGradId}" x1="0" y1="0" x2="0" y2="1">
                            <stop offset="0%" stop-color="#FFFFFF" stop-opacity="0.95" />
                            <stop offset="100%" stop-color="#FFFFFF" stop-opacity="0.06" />
                        </linearGradient>
                        <mask id="${maskId}">
                            <rect x="0" y="${padTop}" width="${W}" height="${plotH}" fill="url(#${maskGradId})" />
                        </mask>
                    </defs>
                    ${gridLines}
                    ${seriesSvg}
                    ${xAxisLabels}
                </svg>
                ${legendHtml}
                ${res.metadata?.schemaNote && res.metadata?.dataAvailability === 'PARTIAL'
                    ? `<p class="viz-schema-note">${esc(res.metadata.schemaNote)}</p>` : ''}
            </div>
        `;
        attachInteractiveTooltip(container.querySelector('.viz-stage'));
    }

    /* ----------------------------------------------------------------------
       6. Pie & Doughnut Charts
       ---------------------------------------------------------------------- */
    function renderPieOrDoughnut(container, res, options = {}) {
        const isDoughnut = (options.chartType || res.chartType) !== 'pie';
        const labels = Array.isArray(res.labels) ? res.labels : [];
        const data = (res.datasets?.[0]?.data || []).map(v => Math.max(0, Number(v) || 0));
        const unit = res.unit || res.metadata?.unit || '';
        const currency = res.metadata?.currency || '';
        const total = data.reduce((a, b) => a + b, 0);

        if (!labels.length || total <= 0) {
            renderEmpty(container, 'No breakdown values', res.metadata?.schemaNote || 'Zero total recorded for this breakdown.');
            return;
        }

        const size = 210;
        const cx = size / 2;
        const cy = size / 2;
        const r = 82;
        const innerR = isDoughnut ? 54 : 0;

        let angle = -Math.PI / 2;
        const slices = labels.map((lbl, i) => {
            const val = data[i] || 0;
            if (val <= 0) return '';
            const frac = val / total;
            const sweep = frac * Math.PI * 2;
            const end = angle + sweep;
            const largeArc = sweep > Math.PI ? 1 : 0;
            const x1 = cx + r * Math.cos(angle);
            const y1 = cy + r * Math.sin(angle);
            const x2 = cx + r * Math.cos(end);
            const y2 = cy + r * Math.sin(end);

            let d;
            if (frac >= 0.9999) {
                d = `M ${cx} ${cy - r} A ${r} ${r} 0 1 1 ${cx - 0.01} ${cy - r} Z`;
            } else if (isDoughnut) {
                const ix1 = cx + innerR * Math.cos(end);
                const iy1 = cy + innerR * Math.sin(end);
                const ix2 = cx + innerR * Math.cos(angle);
                const iy2 = cy + innerR * Math.sin(angle);
                d = `M ${x1.toFixed(2)} ${y1.toFixed(2)} A ${r} ${r} 0 ${largeArc} 1 ${x2.toFixed(2)} ${y2.toFixed(2)} L ${ix1.toFixed(2)} ${iy1.toFixed(2)} A ${innerR} ${innerR} 0 ${largeArc} 0 ${ix2.toFixed(2)} ${iy2.toFixed(2)} Z`;
            } else {
                d = `M ${cx} ${cy} L ${x1.toFixed(2)} ${y1.toFixed(2)} A ${r} ${r} 0 ${largeArc} 1 ${x2.toFixed(2)} ${y2.toFixed(2)} Z`;
            }
            angle = end;
            const color = PALETTE[i % PALETTE.length];
            const pct = Math.round(frac * 100);
            return `
                <path d="${d}" fill="${color}" class="viz-pie-slice" tabindex="0"
                      data-tip-title="${esc(lbl)}" data-tip-value="${esc(formatNumber(val, unit, currency))}" data-tip-meta="${pct}%" />
            `;
        }).join('');

        const legendRows = labels.map((lbl, i) => {
            const val = data[i] || 0;
            const pct = Math.round((val / total) * 100);
            return `
                <div class="viz-pie-legend-row">
                    <span class="viz-legend-swatch" style="background:${PALETTE[i % PALETTE.length]}"></span>
                    <span class="viz-pie-legend-lbl">${esc(lbl)}</span>
                    <strong class="viz-pie-legend-val">${esc(formatNumber(val, unit, currency))}</strong>
                    <span class="viz-pie-legend-pct">${pct}%</span>
                </div>
            `;
        }).join('');

        container.removeAttribute('aria-busy');
        container.innerHTML = `
            <div class="viz-stage viz-stage--pie">
                <div class="viz-tooltip" role="tooltip" aria-hidden="true"></div>
                <div class="viz-pie-layout">
                    <div class="viz-pie-svg-wrap">
                        <svg class="viz-svg viz-svg--animate" viewBox="0 0 ${size} ${size}" role="img" aria-label="${esc(res.title || 'Distribution chart')}">
                            ${slices}
                            ${isDoughnut ? `
                                <text x="${cx}" y="${cy - 4}" text-anchor="middle" class="viz-donut-total">${esc(formatCompactAxis(total, unit, currency))}</text>
                                <text x="${cx}" y="${cy + 14}" text-anchor="middle" class="viz-donut-label">Total</text>
                            ` : ''}
                        </svg>
                    </div>
                    <div class="viz-pie-legend">${legendRows}</div>
                </div>
            </div>
        `;
        attachInteractiveTooltip(container.querySelector('.viz-stage'));
    }

    /* ----------------------------------------------------------------------
       7. Scatter Plot
       ---------------------------------------------------------------------- */
    function renderScatterChart(container, res, options = {}) {
        const datasets = Array.isArray(res.datasets) ? res.datasets : [];
        const points = [];
        datasets.forEach((ds, dIdx) => {
            const rawPts = Array.isArray(ds.points) && ds.points.length
                ? ds.points
                : (ds.data || []).map((y, idx) => (y == null ? null : { x: idx + 1, y: Number(y), label: res.labels?.[idx] || `#${idx + 1}` })).filter(Boolean);
            rawPts.forEach(p => points.push({ x: Number(p.x) || 0, y: Number(p.y) || 0, label: p.label || ds.label, series: ds.label, color: PALETTE[dIdx % PALETTE.length] }));
        });

        if (!points.length) {
            renderEmpty(container, 'No scatter points available', res.metadata?.schemaNote);
            return;
        }

        const maxX = computeNiceMax(Math.max(...points.map(p => p.x)));
        const maxY = computeNiceMax(Math.max(...points.map(p => p.y)));
        const W = 620;
        const H = options.height || 236;
        const padLeft = 48;
        const padRight = 18;
        const padTop = 18;
        const padBottom = 32;
        const plotW = W - padLeft - padRight;
        const plotH = H - padTop - padBottom;
        const unit = res.unit || res.metadata?.unit || '';
        const currency = res.metadata?.currency || '';

        const grid = [0, 0.25, 0.5, 0.75, 1].map(t => {
            const y = padTop + plotH * (1 - t);
            return `
                <line x1="${padLeft}" y1="${y.toFixed(1)}" x2="${W - padRight}" y2="${y.toFixed(1)}" class="viz-gridline" />
                <text x="${padLeft - 8}" y="${(y + 3.5).toFixed(1)}" text-anchor="end" class="viz-axis-label">${esc(formatCompactAxis(maxY * t, unit, currency))}</text>
            `;
        }).join('');

        const circles = points.map(p => {
            const cx = padLeft + (p.x / maxX) * plotW;
            const cy = padTop + plotH - (p.y / maxY) * plotH;
            return `
                <circle cx="${cx.toFixed(1)}" cy="${cy.toFixed(1)}" r="5.5" fill="${p.color}" fill-opacity="0.82"
                        stroke="var(--bg-elevated)" stroke-width="1.5" class="viz-point" tabindex="0"
                        data-tip-title="${esc(p.label)}" data-tip-value="${esc(formatNumber(p.y, unit, currency))}" data-tip-meta="${esc(p.series || '')}" />
            `;
        }).join('');

        container.removeAttribute('aria-busy');
        container.innerHTML = `
            <div class="viz-stage">
                <div class="viz-tooltip" role="tooltip" aria-hidden="true"></div>
                <svg class="viz-svg viz-svg--animate" viewBox="0 0 ${W} ${H}" preserveAspectRatio="xMidYMid meet" role="img" aria-label="${esc(res.title || 'Scatter plot')}">
                    ${grid}
                    ${circles}
                </svg>
            </div>
        `;
        attachInteractiveTooltip(container.querySelector('.viz-stage'));
    }

    /* ----------------------------------------------------------------------
       8. Reusable DotMatrixChart Component (Section 6)
       Proportional vertical dot columns (max 5 rows), peak column highlight,
       hover tooltips, and accessible summary — NEVER random decorative dots.
       ---------------------------------------------------------------------- */
    function renderDotMatrix(container, config) {
        if (!container) return;
        const items = Array.isArray(config?.items) ? config.items : [];
        const scheme = config?.scheme === 'blue' ? 'blue' : (config?.scheme === 'pink' ? 'pink' : 'green');
        const unit = config?.unit || '';
        const maxRows = config?.maxRows || 5;

        if (!items.length) {
            container.innerHTML = `<div class="dotm-empty">No bucket data</div>`;
            return;
        }

        const values = items.map(it => Math.max(0, Number(it.value) || 0));
        const maxVal = Math.max(...values);
        const peakIdx = maxVal > 0 ? values.indexOf(maxVal) : -1;

        const colsHtml = items.map((it, idx) => {
            const v = values[idx];
            const dots = maxVal <= 0 ? 1 : (v <= 0 ? 1 : Math.max(1, Math.min(maxRows, Math.ceil((v / maxVal) * maxRows))));
            const isPeak = idx === peakIdx && v > 0;
            const isZero = v <= 0;
            const cells = Array.from({ length: dots }, (_, r) => {
                const opacity = isZero ? '0.28' : (isPeak ? '1' : String((0.42 + (r / Math.max(1, dots)) * 0.28).toFixed(2)));
                return `<span class="dotm-cell dotm-cell--${scheme} ${isPeak ? 'is-peak' : ''}" style="opacity:${opacity}"></span>`;
            }).join('');
            return `
                <div class="dotm-col ${isPeak ? 'is-peak' : ''}" tabindex="0"
                     data-tip-title="${esc(it.label)}"
                     data-tip-value="${esc(formatNumber(v, unit))}"
                     data-tip-meta="${isPeak ? 'Peak bucket' : `Scale: 1 dot ≈ ${formatCompactAxis(Math.max(1, maxVal / maxRows), unit)}`}">
                    ${cells}
                </div>
            `;
        }).join('');

        container.innerHTML = `
            <div class="viz-stage viz-stage--dotm">
                <div class="viz-tooltip" role="tooltip" aria-hidden="true"></div>
                <div class="dotm-grid" role="img" aria-label="${esc(config.ariaLabel || 'Dot matrix distribution')}">
                    ${colsHtml}
                </div>
            </div>
        `;
        attachInteractiveTooltip(container.querySelector('.viz-stage'));
    }

    /* ----------------------------------------------------------------------
       9. Reusable Progress Distribution Bars (Section 4 — Workforce Summary)
       Consistent denominator, muted track, rounded edges, diagonal SVG texture.
       ---------------------------------------------------------------------- */
    function renderProgressDistribution(container, items, denominator) {
        if (!container) return;
        if (!Array.isArray(items) || !items.length) {
            renderEmpty(container, 'No category breakdown available', '');
            return;
        }
        const denom = Math.max(1, Number(denominator) || items.reduce((a, b) => a + (Number(b.value) || 0), 0));
        container.innerHTML = `
            <div class="prog-dist-list">
                ${items.map(item => {
                    const val = Math.max(0, Number(item.value) || 0);
                    const pct = Math.min(100, Math.round((val / denom) * 100));
                    const tone = ['green', 'blue', 'pink', 'editorial'].includes(item.tone) ? item.tone : 'blue';
                    return `
                        <div class="prog-dist-item">
                            <div class="prog-dist-head">
                                <span class="prog-dist-label">${esc(item.label)}</span>
                                <span class="prog-dist-val">
                                    <strong>${esc(item.displayValue || formatNumber(val, item.unit))}</strong>
                                    <span class="prog-dist-pct">${pct}%</span>
                                </span>
                            </div>
                            <div class="prog-dist-track" role="progressbar" aria-valuenow="${pct}" aria-valuemin="0" aria-valuemax="100" aria-label="${esc(item.label)}: ${pct}%">
                                <div class="prog-dist-fill prog-dist-fill--${tone}" style="width:${val > 0 ? Math.max(6, pct) : 0}%"></div>
                            </div>
                        </div>
                    `;
                }).join('')}
            </div>
        `;
    }

    /* ----------------------------------------------------------------------
       10. Organizational Hierarchy Tree (`hierarchy_tree`)
       ---------------------------------------------------------------------- */
    function renderHierarchyTree(container, res) {
        const root = res.hierarchy;
        if (!root) {
            renderEmpty(container, 'Hierarchy unavailable', res.metadata?.schemaNote || 'No organizational hierarchy nodes returned.');
            return;
        }

        function renderBranch(node, depth = 0) {
            const children = Array.isArray(node.children) ? node.children : [];
            const roleTag = node.role ? `<span class="htree-role">${esc(node.role)}</span>` : '';
            const countTag = node.value != null ? `<span class="htree-count">${esc(node.value)}</span>` : '';
            const statusDot = node.attributes?.employmentStatus
                ? `<span class="status-dot status-dot--${node.attributes.employmentStatus === 'ACTIVE' ? 'success' : 'warning'}" aria-hidden="true"></span>`
                : '';

            if (!children.length) {
                return `
                    <li class="htree-leaf">
                        <div class="htree-node htree-node--depth-${Math.min(3, depth)}">
                            ${statusDot}
                            <span class="htree-label">${esc(node.label)}</span>
                            ${roleTag}
                            ${countTag}
                        </div>
                    </li>
                `;
            }

            return `
                <li class="htree-branch">
                    <details ${depth < 2 ? 'open' : ''}>
                        <summary class="htree-node htree-node--depth-${Math.min(3, depth)}">
                            <span class="htree-caret" aria-hidden="true"></span>
                            <span class="htree-label">${esc(node.label)}</span>
                            ${roleTag}
                            ${countTag}
                        </summary>
                        <ul class="htree-children">
                            ${children.slice(0, 60).map(ch => renderBranch(ch, depth + 1)).join('')}
                            ${children.length > 60 ? `<li class="htree-leaf htree-more">+${children.length - 60} more members</li>` : ''}
                        </ul>
                    </details>
                </li>
            `;
        }

        container.removeAttribute('aria-busy');
        container.innerHTML = `
            <div class="viz-stage viz-stage--tree">
                <ul class="htree-root">${renderBranch(root, 0)}</ul>
                ${res.metadata?.schemaNote ? `<p class="viz-schema-note">${esc(res.metadata.schemaNote)}</p>` : ''}
            </div>
        `;
    }

    /* ----------------------------------------------------------------------
       11. Node-Edge Relationship Graph (`node_edge_graph`)
       Layered SVG graph by node type (DEPARTMENT -> EMPLOYEE -> MODULE/MEETING)
       with interactive hover highlighting of connected edges.
       ---------------------------------------------------------------------- */
    function renderNodeEdgeGraph(container, res) {
        const nodes = Array.isArray(res.nodes) ? res.nodes.slice(0, 48) : [];
        const nodeIdSet = new Set(nodes.map(n => n.id));
        const edges = (Array.isArray(res.edges) ? res.edges : []).filter(e => nodeIdSet.has(e.source) && nodeIdSet.has(e.target));

        if (!nodes.length) {
            renderEmpty(container, 'No relationship graph nodes', res.metadata?.schemaNote || 'No connected records found in the selected scope.', res.metadata?.dataAvailability === 'UNAVAILABLE' ? 'unavailable' : 'empty');
            return;
        }

        const groups = {};
        nodes.forEach(n => {
            const t = String(n.type || 'OTHER').toUpperCase();
            if (!groups[t]) groups[t] = [];
            groups[t].push(n);
        });
        const typeOrder = Object.keys(groups);
        const typeColor = {
            DEPARTMENT: '#2563EB',
            EMPLOYEE: '#111111',
            TRAINING_MODULE: '#16A34A',
            MEETING: '#C56A24',
            ORGANIZATION: '#784019'
        };

        const W = 720;
        const H = Math.max(260, Math.min(380, 90 + Math.max(...Object.values(groups).map(g => g.length)) * 28));
        const colStep = W / (typeOrder.length + 1);
        const pos = {};

        typeOrder.forEach((t, cIdx) => {
            const list = groups[t];
            const x = colStep * (cIdx + 1);
            const yStep = (H - 56) / Math.max(1, list.length);
            list.forEach((n, rIdx) => {
                pos[n.id] = { x, y: 36 + yStep * (rIdx + 0.5), color: typeColor[t] || '#737373', node: n };
            });
        });

        const edgesSvg = edges.map(e => {
            const s = pos[e.source];
            const t = pos[e.target];
            if (!s || !t) return '';
            const mx = (s.x + t.x) / 2;
            return `<path d="M ${s.x.toFixed(1)} ${s.y.toFixed(1)} C ${mx.toFixed(1)} ${s.y.toFixed(1)}, ${mx.toFixed(1)} ${t.y.toFixed(1)}, ${t.x.toFixed(1)} ${t.y.toFixed(1)}"
                          class="ngraph-edge" data-src="${esc(e.source)}" data-dst="${esc(e.target)}" />`;
        }).join('');

        const nodesSvg = nodes.map(n => {
            const p = pos[n.id];
            const shortLbl = String(n.label || '').length > 18 ? String(n.label).slice(0, 17) + '…' : String(n.label || '');
            return `
                <g class="ngraph-node" data-node-id="${esc(n.id)}" tabindex="0"
                   data-tip-title="${esc(n.label)}" data-tip-value="${esc(n.type || 'Node')}" data-tip-meta="${esc(n.group || '')}">
                    <circle cx="${p.x.toFixed(1)}" cy="${p.y.toFixed(1)}" r="7.5" fill="${p.color}" stroke="var(--bg-elevated)" stroke-width="2" />
                    <text x="${(p.x + 12).toFixed(1)}" y="${(p.y + 3.5).toFixed(1)}" class="ngraph-label">${esc(shortLbl)}</text>
                </g>
            `;
        }).join('');

        const headersSvg = typeOrder.map((t, cIdx) => `
            <text x="${(colStep * (cIdx + 1)).toFixed(1)}" y="18" text-anchor="middle" class="viz-axis-label">${esc(t.replace(/_/g, ' '))}</text>
        `).join('');

        container.removeAttribute('aria-busy');
        container.innerHTML = `
            <div class="viz-stage viz-stage--graph">
                <div class="viz-tooltip" role="tooltip" aria-hidden="true"></div>
                <svg class="viz-svg viz-svg--animate" viewBox="0 0 ${W} ${H}" preserveAspectRatio="xMidYMid meet" role="img" aria-label="${esc(res.title || 'Relationship graph')}">
                    ${headersSvg}
                    ${edgesSvg}
                    ${nodesSvg}
                </svg>
                ${res.metadata?.schemaNote ? `<p class="viz-schema-note">${esc(res.metadata.schemaNote)}</p>` : ''}
            </div>
        `;

        const stage = container.querySelector('.viz-stage');
        const edgeEls = stage.querySelectorAll('.ngraph-edge');
        stage.querySelectorAll('.ngraph-node').forEach(nodeEl => {
            const id = nodeEl.getAttribute('data-node-id');
            const highlight = () => {
                edgeEls.forEach(ed => {
                    const hit = ed.getAttribute('data-src') === id || ed.getAttribute('data-dst') === id;
                    ed.classList.toggle('is-active', hit);
                    ed.classList.toggle('is-dim', !hit);
                });
            };
            const reset = () => edgeEls.forEach(ed => ed.classList.remove('is-active', 'is-dim'));
            nodeEl.addEventListener('mouseenter', highlight);
            nodeEl.addEventListener('focus', highlight);
            nodeEl.addEventListener('mouseleave', reset);
            nodeEl.addEventListener('blur', reset);
        });
        attachInteractiveTooltip(stage);
    }

    /* ----------------------------------------------------------------------
       12. Master Dispatcher: KanishkCharts.render(container, chartResponse, opts)
       ---------------------------------------------------------------------- */
    function render(container, res, options = {}) {
        if (!container) return;
        if (!res) {
            renderEmpty(container, 'No chart data', 'Waiting for backend response.');
            return;
        }
        const avail = String(res.metadata?.dataAvailability || '').toUpperCase();
        if (avail === 'UNAVAILABLE') {
            renderEmpty(
                container,
                `${res.title || 'Metric'} unavailable in current schema`,
                res.metadata?.schemaNote || 'This metric requires database columns that are not present in the active schema.',
                'unavailable'
            );
            return;
        }
        if (avail === 'NO_DATA') {
            renderEmpty(
                container,
                `No records for ${res.title || 'selected metric'}`,
                res.metadata?.schemaNote || 'No real database records were found for the chosen date range and filters.',
                'empty'
            );
            return;
        }

        const type = String(options.chartType || res.chartType || 'bar').toLowerCase();
        switch (type) {
            case 'zentra_bar':
                return renderZentraBar(container, res, options);
            case 'bar':
            case 'stacked_bar':
                return renderBarChart(container, res, { ...options, chartType: type });
            case 'line':
            case 'area':
            case 'step':
                return renderLineOrStepChart(container, res, { ...options, chartType: type });
            case 'pie':
            case 'doughnut':
                return renderPieOrDoughnut(container, res, { ...options, chartType: type });
            case 'scatter':
                return renderScatterChart(container, res, options);
            case 'dot_matrix': {
                const labels = res.labels || [];
                const data = res.datasets?.[0]?.data || [];
                return renderDotMatrix(container, {
                    items: labels.map((l, i) => ({ label: l, value: data[i] })),
                    scheme: options.scheme || 'blue',
                    unit: res.unit || '',
                    ariaLabel: res.title
                });
            }
            case 'progress_distribution': {
                const labels = res.labels || [];
                const data = res.datasets?.[0]?.data || [];
                const tones = ['green', 'blue', 'pink', 'editorial'];
                return renderProgressDistribution(
                    container,
                    labels.map((l, i) => ({ label: l, value: data[i], tone: tones[i % tones.length], unit: res.unit })),
                    options.denominator
                );
            }
            case 'hierarchy_tree':
                return renderHierarchyTree(container, res);
            case 'node_edge_graph':
                return renderNodeEdgeGraph(container, res);
            default:
                return renderBarChart(container, res, options);
        }
    }

    window.KanishkCharts = {
        render,
        renderZentraBar,
        renderBarChart,
        renderLineOrStepChart,
        renderPieOrDoughnut,
        renderScatterChart,
        renderDotMatrix,
        renderProgressDistribution,
        renderHierarchyTree,
        renderNodeEdgeGraph,
        renderLoading,
        renderEmpty,
        renderError,
        formatNumber,
        formatCompactAxis
    };
})();
