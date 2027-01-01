#!/usr/bin/env python3
"""Regression controls for list scrolling and localized signature diagnostics."""
import importlib.util
import json
from pathlib import Path
import sys
import tempfile
import unittest
from unittest.mock import Mock, patch
import xml.etree.ElementTree as ET

sys.dont_write_bytecode = True
ROOT = Path(__file__).resolve().parents[1]

def load(name, filename):
    spec = importlib.util.spec_from_file_location(name, ROOT / 'scripts' / filename)
    module = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(module)
    return module

em = load('observation_emulator', 'emulator-test.py')
sig = load('observation_signature', 'signature-acceptance.py')
lc = load('observation_lifecycle', 'lifecycle-acceptance.py')

def resource(locale, key):
    tree = ET.parse(ROOT / 'app/src/main/res' / locale / 'strings.xml')
    return next(n.text for n in tree.getroot() if n.get('name') == key)

class LifecycleSearch(unittest.TestCase):
    def search(self, *, target=True, duplicate=False, end=7, initial=0,
               bounds='[0,72][1080,1850]', empty=False, changing=False,
               timeout=12, delayed=False, target_position=None, appear_at=None):
        """Exercise the real wait/matching/scroll/tap chain, with no adb or clock IO."""
        state = {'position': initial, 'clock': 0, 'swipes': [], 'swipe_times': [], 'taps': [], 'screens': 0}

        def screen():
            state['screens'] += 1
            nodes = [ET.Element('node', text='', bounds=bounds, scrollable='true'),
                     ET.Element('node', text='Theta', bounds='[16,80][150,120]'),
                     ET.Element('node', text=f'Fixture · 2.0 / {state["position"]}',
                                bounds='[16,140][600,180]'),
                     ET.Element('node', text='Uninstall Fixture?', bounds='[16,200][600,240]'),
                     ET.Element('node', text='Uninstall Fixture other', bounds='[16,250][600,290]'),
                     ET.Element('node', text='Uninstall data', bounds='[16,300][600,340]')]
            target_at = end if target_position is None else target_position
            ready_at = appear_at if appear_at is not None else (3 if delayed else 0)
            if target and state['position'] == target_at and state['clock'] >= ready_at:
                nodes.append(ET.Element('node', text='Uninstall Fixture', bounds='[16,400][600,448]'))
                if duplicate:
                    nodes.append(ET.Element('node', text='Uninstall Fixture', bounds='[16,500][600,548]'))
            if empty:
                return []
            return nodes

        def adb(*args, **kwargs):
            if args == ('shell', 'wm', 'size'):
                return 'Physical size: 1080x1920'
            if args[:3] == ('shell', 'input', 'swipe'):
                x1, y1, x2, y2 = map(int, args[3:7])
                down = y1 > y2
                state['swipes'].append((x1, y1, x2, y2))
                state['swipe_times'].append(state['clock'])
                bx1, by1, bx2, by2 = lc.rect(ET.Element('node', bounds=bounds))
                if bx1 < x1 == x2 < bx2 and by1 < min(y1, y2) < max(y1, y2) < by2:
                    if changing:
                        state['position'] += 1
                    else:
                        state['position'] = min(end, state['position'] + 1) if down else max(0, state['position'] - 1)
                return ''
            if args[:3] == ('shell', 'input', 'tap'):
                state['taps'].append(tuple(map(int, args[3:])))
                return ''
            raise AssertionError(f'Unexpected adb: {args}')

        def sleep(seconds):
            state['clock'] += seconds

        with tempfile.TemporaryDirectory() as output, patch.object(lc, 'OUTPUT', Path(output)), \
                patch.object(lc.em, 'screen', side_effect=screen), \
                patch.object(lc.em, 'crashed', return_value=False), \
                patch.object(lc, 'adb', side_effect=adb), \
                patch.object(lc.em, 'adb', side_effect=adb), \
                patch.object(lc.time, 'monotonic', side_effect=lambda: state['clock']), \
                patch.object(lc.time, 'sleep', side_effect=sleep), patch.object(lc, 'TIMEOUT', timeout):
            try:
                lc.tap('Uninstall Fixture')
            except lc.FAIL as error:
                state['error'] = str(error)
                state['failure_trace'] = json.loads((Path(output) / ('FAILED-' + lc.CURRENT) / 'search.json').read_text(encoding='utf-8'))
        return state

    def test_exact_uninstall_below_visible_header(self):
        state = self.search()
        self.assertNotIn('error', state)
        self.assertEqual([(308, 424)], state['taps'])
        self.assertEqual(8, len(state['swipes']))  # up to the top, then seven down
        self.assertLessEqual(state['screens'], 10, 'Reuse the observed XML for each swipe')

    def test_offscreen_target_requires_swiping_actual_body(self):
        state = self.search(bounds='[100,1550][980,1850]')
        self.assertNotIn('error', state)
        self.assertEqual([(308, 424)], state['taps'])
        self.assertEqual(8, len(state['swipes']))

    def test_missing_or_invalid_scroll_body_never_swipes(self):
        for bounds in ('', '[0,0][0,0]', '[0,-100][1080,100]', '[0,0][1080,40]'):
            with self.subTest(bounds=bounds):
                nodes = [ET.Element('node', bounds=bounds, scrollable='true')]
                with patch.object(lc, 'adb') as adb:
                    self.assertFalse(lc.scroll(True, nodes))
                    adb.assert_not_called()

    def test_search_reaches_target_above_initial_viewport(self):
        state = self.search(end=7, initial=7, target_position=1)
        self.assertNotIn('error', state)
        self.assertEqual(6, len(state['swipes']))
        self.assertTrue(all(y1 < y2 for _, y1, _, y2 in state['swipes']))
        self.assertEqual([(308, 424)], state['taps'])

    def test_visible_target_is_not_moved_before_tapping(self):
        state = self.search(end=0)
        self.assertNotIn('error', state)
        self.assertEqual([], state['swipes'])
        self.assertEqual([(308, 424)], state['taps'])

    def clipped_tap(self, target_bounds, *, toolbar=False):
        root = ET.Element('node', bounds='[0,0][1080,2340]')
        body = ET.SubElement(root, 'node', bounds='[0,268][1080,2208]', scrollable='true')
        ET.SubElement(root if toolbar else body, 'node', text='Fixture page',
                      bounds=target_bounds)
        state = {'clock': 0, 'taps': [], 'swipes': []}

        def adb(*args, **kwargs):
            if args[:3] == ('shell', 'input', 'tap'):
                state['taps'].append(tuple(map(int, args[3:])))
            elif args[:3] == ('shell', 'input', 'swipe'):
                state['swipes'].append(args[3:])
            else:
                raise AssertionError(f'Unexpected adb: {args}')
            return ''

        def sleep(seconds):
            state['clock'] += seconds

        with tempfile.TemporaryDirectory() as output, patch.object(lc, 'OUTPUT', Path(output)), \
                patch.object(lc.em, 'screen', return_value=list(root.iter('node'))), \
                patch.object(lc.em, 'crashed', return_value=False), \
                patch.object(lc, 'adb', side_effect=adb), \
                patch.object(lc.em, 'adb', side_effect=adb), \
                patch.object(lc.time, 'monotonic', side_effect=lambda: state['clock']), \
                patch.object(lc.time, 'sleep', side_effect=sleep), patch.object(lc, 'TIMEOUT', 3):
            try:
                lc.tap('Fixture page')
            except lc.FAIL as error:
                state['error'] = str(error)
        return state

    def test_tap_uses_visible_bottom_slice_from_reviewer_geometry(self):
        state = self.clipped_tap('[44,2157][1036,2289]')
        self.assertNotIn('error', state)
        self.assertEqual([(540, 2182)], state['taps'])
        self.assertEqual([], state['swipes'])

    def test_tap_uses_visible_top_slice_below_fixed_toolbar(self):
        state = self.clipped_tap('[44,175][1036,307]')
        self.assertNotIn('error', state)
        self.assertEqual([(540, 287)], state['taps'])

    def test_tap_clips_both_axes_to_ancestor(self):
        state = self.clipped_tap('[900,2157][1200,2289]')
        self.assertEqual([(990, 2182)], state['taps'])

    def test_tap_does_not_clip_toolbar_to_unrelated_scroll_body(self):
        state = self.clipped_tap('[33,175][248,230]', toolbar=True)
        self.assertNotIn('error', state)
        self.assertEqual([(140, 202)], state['taps'])
        self.assertEqual([], state['swipes'])

    def test_tap_never_uses_fully_clipped_or_invalid_bounds(self):
        for bounds in ('[44,2208][1036,2340]', '[44,80][1036,268]',
                       '[1100,300][1200,400]', '[44,400][44,500]', ''):
            with self.subTest(bounds=bounds):
                state = self.clipped_tap(bounds)
                self.assertEqual([], state['taps'])
                self.assertIn('timed out', state.get('error', ''))
                self.assertLessEqual(state['clock'], 3.3)

    def test_missing_target_rechecks_list_with_a_pause_under_original_deadline(self):
        state = self.search(target=False, initial=3)
        self.assertIn('timed out', state.get('error', ''))
        self.assertEqual([], state['taps'])
        self.assertGreater(len(state['swipes']), 12)  # complete sweep, then a later rescan
        pauses = [b - a for a, b in zip(state['swipe_times'], state['swipe_times'][1:])]
        self.assertTrue(any(pause >= 2 for pause in pauses), 'Do not continuously flip between ends')
        self.assertLessEqual(state['clock'], 12.3)
        self.assertLessEqual(len(state['failure_trace']['observations']), 40)
        self.assertEqual(12, state['failure_trace']['timeout'])
        self.assertTrue(any(o['action'] == 'swipe' for o in state['failure_trace']['observations']))

    def test_async_target_above_finished_sweep_is_found(self):
        state = self.search(end=3, target_position=0, appear_at=10, timeout=30)
        self.assertNotIn('error', state)
        self.assertEqual([(308, 424)], state['taps'])
        self.assertGreaterEqual(state['clock'], 10)
        self.assertLess(state['clock'], 30)

    def test_async_target_below_restarted_sweep_is_found(self):
        state = self.search(end=3, target_position=3, appear_at=10, timeout=30)
        self.assertNotIn('error', state)
        self.assertEqual([(308, 424)], state['taps'])
        self.assertGreaterEqual(state['clock'], 10)
        self.assertLess(state['clock'], 30)

    def test_unchanged_short_list_pauses_and_observes_late_target(self):
        state = self.search(end=0, delayed=True)
        self.assertNotIn('error', state)
        self.assertEqual(4, len(state['swipes']))  # second sweep only after the pause
        self.assertGreaterEqual(state['swipe_times'][2] - state['swipe_times'][1], 2)
        self.assertEqual([(308, 424)], state['taps'])

    def test_duplicate_exact_target_never_taps_either(self):
        state = self.search(end=0, duplicate=True)
        self.assertIn('Ambiguous', state.get('error', ''))
        self.assertEqual([], state['taps'])
        self.assertEqual([], state['swipes'])

    def test_empty_dump_never_drives_a_blind_swipe(self):
        state = self.search(empty=True)
        self.assertIn('timed out', state.get('error', ''))
        self.assertEqual([], state['swipes'])
        self.assertEqual([], state['taps'])

    def test_changing_list_has_a_hard_sweep_bound(self):
        state = self.search(target=False, changing=True, timeout=60)
        self.assertIn('list end', state.get('error', ''))
        self.assertEqual(30, len(state['swipes']))
        self.assertEqual([], state['taps'])
        self.assertLess(state['clock'], 60)

    def test_swipe_stays_in_observed_scroll_body_not_display_fraction(self):
        nodes = [ET.Element('node', bounds='[100,1550][980,1850]', scrollable='true')]
        with patch.object(lc.em, 'screen', return_value=nodes), \
                patch.object(lc, 'adb', return_value='Physical size: 1080x1920') as adb:
            lc.scroll(True)
            args = adb.call_args.args
            self.assertEqual(('shell', 'input', 'swipe'), args[:3])
            x1, y1, x2, y2 = map(int, args[3:7])
            self.assertTrue(100 < x1 == x2 < 980)
            self.assertTrue(1550 < y2 < y1 < 1850)
            self.assertEqual(1, adb.call_count, 'XML bounds avoid a wm size round trip')

    def continuous_search(self, *, initial=0, target=True, duplicate=False, fault=False, fling_gain=3):
        """Model pixel displacement, including overshoot, rather than one page per swipe.

        The reviewer trace alternates disjoint top/bottom viewports. The 3x gain
        here is a stress control, not a measured emulator fling coefficient.
        """
        state = {'offset': initial, 'clock': 0, 'taps': [], 'swipes': [], 'views': []}
        top, bottom, end = 136, 2208, 3000
        target_top = 4500 if fault else 2400
        target_bottom = target_top + 48
        label = 'Managed scope failed; disabled; restart required' if fault else 'Uninstall Fixture'

        def screen():
            state['clock'] += 2.3 if fault else 2
            offset = state['offset']
            state['views'].append(offset)
            nodes = [ET.Element('node', bounds=f'[0,{top}][1080,{bottom}]', scrollable='true')]
            # Stable content anchors move in pixel space and establish real endpoints.
            for y in range(180, 5200, 100):
                if top <= y - offset and y + 40 - offset <= bottom:
                    nodes.append(ET.Element('node', text=f'row {y}',
                                            bounds=f'[44,{y-offset}][1036,{y+40-offset}]'))
            if target and top <= target_top - offset and target_bottom - offset <= bottom:
                nodes.append(ET.Element('node', text=label,
                    bounds=f'[44,{target_top-offset}][1036,{target_bottom-offset}]'))
                if duplicate:
                    nodes.append(ET.Element('node', text='Uninstall Fixture',
                        bounds=f'[44,{target_top-offset+60}][1036,{target_bottom-offset+60}]'))
            return nodes

        def adb(*args, **kwargs):
            if args[:3] == ('shell', 'input', 'swipe'):
                x1, y1, x2, y2, duration = map(int, args[3:])
                self.assertTrue(0 < x1 == x2 < 1080)
                self.assertTrue(top < min(y1, y2) < max(y1, y2) < bottom)
                state['swipes'].append((y1, y2, duration))
                state['clock'] += duration / 1000
                gain = (1 if duration == 800 else fling_gain) if fault else 3
                state['offset'] = max(0, min(end, state['offset'] + gain * (y1 - y2)))
            elif args[:3] == ('shell', 'input', 'tap'):
                x, y = map(int, args[3:])
                self.assertTrue(top < y < bottom)
                self.assertTrue(target_top <= y + state['offset'] <= target_bottom)
                state['taps'].append((x, y))
            else:
                raise AssertionError(f'Unexpected adb: {args}')
            return ''

        def sleep(seconds):
            state['clock'] += seconds

        with tempfile.TemporaryDirectory() as output, patch.object(lc, 'OUTPUT', Path(output)), \
                patch.object(lc.em, 'screen', side_effect=screen), \
                patch.object(lc.em, 'crashed', return_value=False), \
                patch.object(lc, 'adb', side_effect=adb), \
                patch.object(lc.em, 'adb', side_effect=adb), \
                patch.object(lc.time, 'monotonic', side_effect=lambda: state['clock']), \
                patch.object(lc.time, 'sleep', side_effect=sleep), patch.object(lc, 'TIMEOUT', 30):
            try:
                if fault:
                    status = lc.matching(label, lambda value: value == label, timeout=20,
                                         start_at_bottom=True)
                    state['status'] = status.get('text')
                else:
                    lc.tap('Uninstall Fixture')
            except lc.FAIL as error:
                state['error'] = str(error)
                state['trace'] = json.loads((Path(output) / ('FAILED-' + lc.CURRENT) / 'search.json').read_text())
        return state

    def test_fault_status_reached_within_short_deadline(self):
        state = self.continuous_search(fault=True)
        self.assertEqual('Managed scope failed; disabled; restart required', state.get('status'))
        self.assertLess(state['clock'], 20)

    def test_missing_fault_status_still_fails_at_original_deadline(self):
        state = self.continuous_search(fault=True, target=False)
        self.assertIn('error', state)
        self.assertEqual(20, state['trace']['timeout'])
        self.assertEqual(2, sum(o['action'] == 'fling' for o in state['trace']['observations']))
        self.assertGreaterEqual(state['clock'], 20)

    def test_short_first_fling_continues_toward_trailing_fault_card(self):
        state = self.continuous_search(fault=True, fling_gain=1)
        self.assertEqual('Managed scope failed; disabled; restart required', state.get('status'))
        self.assertEqual([0, 1554, 3000], state['views'])
        self.assertLess(state['clock'], 20)

    def test_continuous_scroll_finds_action_between_disjoint_endpoint_views(self):
        for initial in (0, 3000):
            with self.subTest(initial=initial):
                state = self.continuous_search(initial=initial)
                self.assertIsNone(state.get('error'))
                self.assertEqual(1, len(state['taps']))
                self.assertTrue(any(0 < offset < 3000 for offset in state['views']))
                self.assertLess(state['clock'], 30)

    def test_continuous_missing_target_never_taps_or_resets_deadline(self):
        state = self.continuous_search(target=False)
        self.assertRegex(state.get('error', ''), r': (timed out|observation exceeded deadline)$')
        self.assertEqual([], state['taps'])
        self.assertGreaterEqual(state['clock'], 30)
        self.assertLess(state['clock'], 34)
        gestures = [o for o in state['trace']['observations'] if 'gesture' in o]
        self.assertTrue(gestures)
        for observation in gestures:
            self.assertEqual([0, 136, 1080, 2208], observation['scroll_bounds'])
            x1, y1, x2, y2, duration = observation['gesture']
            self.assertEqual((540, 540, 800), (x1, x2, duration))
            self.assertEqual(400, abs(y1 - y2))
            self.assertEqual(observation['direction'] == 'down', y1 > y2)
            self.assertAlmostEqual(.8, observation['swipe_finished_at'] - observation['swipe_started_at'])
            self.assertAlmostEqual(2, observation['at'] - observation['screen_started_at'])

    def test_continuous_duplicate_target_is_rejected_before_tap(self):
        state = self.continuous_search(duplicate=True)
        self.assertIn('Ambiguous', state.get('error', ''))
        self.assertEqual([], state['taps'])

    def test_late_observation_still_fails_existing_deadline(self):
        node = ET.Element('node', text='Uninstall Fixture', bounds='[16,400][600,448]')
        with patch.object(lc.time, 'monotonic', side_effect=[0, 0, 2]):
            with self.assertRaisesRegex(lc.FAIL, 'observation exceeded deadline'):
                lc.wait('uninstall', lambda: node, timeout=1)

    def test_trace_write_failure_preserves_the_observation_error(self):
        nodes = [ET.Element('node', text='Uninstall Fixture'),
                 ET.Element('node', text='Uninstall Fixture')]
        errors = []
        with patch.object(lc.em, 'screen', return_value=nodes), \
                patch.object(lc, 'EVIDENCE_ERRORS', errors), \
                patch.object(Path, 'mkdir', side_effect=OSError('disk unavailable')):
            with self.assertRaisesRegex(lc.FAIL, 'Ambiguous'):
                lc.text('Uninstall Fixture')
        self.assertEqual(1, len(errors))
        self.assertIn('disk unavailable', errors[0])


class DataPackageObservations(unittest.TestCase):
    def test_data_zip_checks_current_empty_state_at_all_four_boundaries(self):
        # Run the real case with deterministic I/O. Each observation must match
        # the UI state, including rejection and both sides of a cold restart.
        for locale in ('values', 'values-zh'):
            with self.subTest(locale=locale):
                expected = iter([
                    resource(locale, 'no_data_packages'),
                    resource(locale, 'operation_failed'),
                    resource(locale, 'no_data_packages'),
                    'Fixture data · 2.0', 'Disable data Fixture data',
                    'Enable data Fixture data', 'Enable data Fixture data', 'Enable data Fixture data',
                    f'Uninstall data {lc.DATA_ID}?',
                    resource(locale, 'no_data_packages'),
                    resource(locale, 'no_data_packages'),
                ])
                observed = []

                def matching(description, predicate, **kwargs):
                    label = next(expected)
                    if label.endswith('data Fixture data'):
                        self.assertEqual('content-desc', kwargs['attribute'])
                    self.assertTrue(predicate(label), f'{description} must match {label!r}')
                    observed.append(label)
                    return ET.Element('node', text=label)

                with patch.object(lc, 'matching', side_effect=matching), \
                        patch.object(lc, 'fresh'), patch.object(lc, 'clear_logs'), \
                        patch.object(lc, 'stage_data'), patch.object(lc, 'data_archive'), \
                        patch.object(lc, 'diagnostic'), patch.object(lc, 'install_data'), \
                        patch.object(lc, 'data_content'), patch.object(lc, 'code_refused') as refused, \
                        patch.object(lc, 'restart'), patch.object(lc, 'tap'), patch.object(lc, 'absent'), \
                        patch.object(lc, 'wait'), patch.object(lc.em, 'tap'), patch.object(lc.em, 'open_plugin_actions') as menu, patch.dict(lc.APKS):
                    lc.data_zip('host.apk', {'normalV1': 'fixture.apk'})
                menu.assert_called_once_with('Fixture data')
                self.assertEqual(4, observed.count(resource(locale, 'no_data_packages')))
                self.assertEqual(2, refused.call_count)
                self.assertEqual([], list(expected))

    def observe_empty_state(self, labels):
        clock = [0]
        nodes = [ET.Element('node', text=label) for label in labels]

        def sleep(seconds):
            clock[0] += seconds

        with tempfile.TemporaryDirectory() as output, patch.object(lc, 'OUTPUT', Path(output)), \
                patch.object(lc.em, 'screen', return_value=nodes), \
                patch.object(lc.em, 'crashed', return_value=False), patch.object(lc, 'adb') as adb, \
                patch.object(lc.time, 'monotonic', side_effect=lambda: clock[0]), \
                patch.object(lc.time, 'sleep', side_effect=sleep), patch.object(lc, 'TIMEOUT', 1):
            try:
                return lc.resource_text('no_data_packages')
            finally:
                adb.assert_not_called()
                self.assertLess(clock[0], 1.5)

    def test_current_localized_empty_state_is_observed(self):
        for locale in ('values', 'values-zh'):
            label = resource(locale, 'no_data_packages')
            with self.subTest(locale=locale):
                self.assertEqual(label, self.observe_empty_state([label]).get('text'))

    def test_other_states_cannot_satisfy_empty_data_assertion(self):
        for locale in ('values', 'values-zh'):
            for labels in ([], ['No selected data packages'], ['Fixture data · 2.0'],
                           [resource(locale, 'no_plugins')], [resource(locale, 'operation_failed')]):
                with self.subTest(locale=locale, labels=labels):
                    with self.assertRaisesRegex(lc.FAIL, 'no_data_packages: timed out'):
                        self.observe_empty_state(labels)

    def test_duplicate_empty_states_are_rejected(self):
        label = resource('values', 'no_data_packages')
        with self.assertRaisesRegex(lc.FAIL, 'Ambiguous match'):
            self.observe_empty_state([label, label])


class PluginActionMenus(unittest.TestCase):
    def test_native_switch_requires_unique_exact_description_and_valid_tap_target(self):
        for module, lookup in ((em, 'wait_for'), (lc, 'matching')):
            with self.subTest(module=module.__name__), patch.object(module, lookup) as find, \
                    patch.object(em if module is em else lc.em, 'tap') as tap:
                module.plugin_switch('Enable Fixture')
                tap.assert_not_called()
                module.plugin_switch('Enable Fixture', toggle=True)
                tap.assert_called_once_with(find.return_value)
                for call, toggle in zip(find.call_args_list, (False, True)):
                    self.assertEqual('content-desc', call.kwargs['attribute'])
                    self.assertEqual(toggle, call.kwargs['for_tap'])
                    if module is em:
                        self.assertTrue(call.kwargs['unique'])
                    self.assertTrue(call.args[1]('Enable Fixture'))
                    self.assertFalse(call.args[1]('Enable Fixture 2'))

    def menu_path(self, *, runner=None, name='Probe', action='Uninstall', duplicate=False,
                  disabled=False, clipped=False, missing=False, missing_action=False):
        runner = em if runner is None else runner
        state = {'clock': 0, 'opened': False, 'taps': [], 'swipes': []}

        def screen():
            root = ET.Element('node', bounds='[0,0][1080,2340]')
            if state['opened']:
                label = f'{action} {name} other' if missing_action else f'{action} {name}'
                ET.SubElement(root, 'node', text=label, bounds='[600,400][1000,460]')
            else:
                body = ET.SubElement(root, 'node', bounds='[0,200][1080,2200]', scrollable='true')
                # Similar labels and another plugin must never select the wrong menu.
                ET.SubElement(body, 'node', {'content-desc': 'More actions for Hello',
                    'bounds': '[900,300][1000,360]'})
                ET.SubElement(body, 'node', text=f'More actions for {name}', bounds='[0,400][400,460]')
                if not missing:
                    for _ in range(2 if duplicate else 1):
                        ET.SubElement(body, 'node', {'content-desc': f'More actions for {name}',
                            'enabled': 'false' if disabled else 'true',
                            'bounds': '[900,2200][1000,2260]' if clipped else '[900,500][1000,560]'})
            return list(root.iter('node'))

        def adb(*args, **kwargs):
            if args[:3] == ('shell', 'input', 'tap'):
                point = tuple(map(int, args[3:]))
                state['taps'].append(point)
                if point == (950, 530):
                    state['opened'] = True
            elif args[:3] == ('shell', 'input', 'swipe'):
                self.assertFalse(state['opened'], 'Never swipe outside a dropdown')
                state['swipes'].append(args[3:])
            else:
                raise AssertionError(args)
            return ''

        def sleep(seconds):
            state['clock'] += seconds

        with tempfile.TemporaryDirectory() as output, patch.object(runner, 'OUTPUT', Path(output)), \
                patch.object(runner, 'screen', side_effect=screen), patch.object(runner, 'adb', side_effect=adb), \
                patch.object(runner, 'crashed', return_value=False), patch.object(runner, 'TIMEOUT', 4), \
                patch.object(runner.time, 'monotonic', side_effect=lambda: state['clock']), \
                patch.object(runner.time, 'sleep', side_effect=sleep):
            try:
                runner.tap_plugin_action(name, action)
            except runner.TestFailure as error:
                state['error'] = str(error)
                trace = Path(output) / 'search.json'
                if trace.exists():
                    state['trace'] = json.loads(trace.read_text(encoding='utf-8'))
        return state

    def test_uninstall_and_rollback_open_exact_plugin_menu_before_action(self):
        for runner, name in ((em, 'Probe'), (lc.em, 'Fixture')):
            for action in ('Uninstall', 'Roll back'):
                with self.subTest(runner=runner.__name__, action=action):
                    state = self.menu_path(runner=runner, name=name, action=action)
                    self.assertNotIn('error', state)
                    self.assertEqual([(950, 530), (800, 430)], state['taps'])
                    self.assertEqual([], state['swipes'])

    def test_duplicate_menu_never_selects_either_plugin(self):
        state = self.menu_path(duplicate=True)
        self.assertIn('Ambiguous', state.get('error', ''))
        self.assertEqual([], state['taps'])

    def test_missing_action_never_swipes_or_taps_similar_menu_item(self):
        state = self.menu_path(missing_action=True)
        self.assertIn('timed out', state.get('error', ''))
        self.assertEqual([(950, 530)], state['taps'])
        self.assertEqual([], state['swipes'])
        self.assertLessEqual(state['clock'], 4)

    def test_menu_label_matches_host_resource(self):
        resources = ET.parse(ROOT / 'app/src/main/res/values/ui_audit_polish_strings.xml').getroot()
        label = next(n.text for n in resources if n.get('name') == 'plugin_more_actions')
        with patch.object(em, 'wait_for', return_value=ET.Element('node', bounds='[0,0][48,48]')) as wait, \
                patch.object(em, 'tap'):
            em.open_plugin_actions('Fixture')
        predicate = wait.call_args.args[1]
        self.assertTrue(predicate(label.replace('%1$s', 'Fixture')))
        self.assertFalse(predicate(label.replace('%1$s', 'Hello')))
        self.assertEqual('content-desc', wait.call_args.kwargs['attribute'])

    def test_lifecycle_uninstall_and_completed_rollback_use_menu_contract(self):
        with patch.object(lc.em, 'tap_plugin_action') as action, patch.object(lc, 'tap') as tap, \
                patch.object(lc, 'text'), patch.object(lc, 'absent'):
            lc.uninstall()
        action.assert_called_once_with('Fixture', 'Uninstall')
        tap.assert_called_once_with('Confirm uninstall')
        with patch.object(lc, 'diagnostic'), patch.object(lc, 'page'), patch.object(lc, 'events', return_value=[]), \
                patch.object(lc, 'back'), patch.object(lc.em, 'assert_plugin_action_absent') as absent:
            lc.rolled_back('normalV2')
        absent.assert_called_once_with('Fixture', 'Roll back')

    def test_missing_disabled_or_clipped_menu_keeps_deadline_and_never_taps(self):
        for reason in ('missing', 'disabled', 'clipped'):
            with self.subTest(reason=reason):
                state = self.menu_path(**{reason: True})
                self.assertIn('timed out', state.get('error', ''))
                self.assertEqual([], state['taps'])
                self.assertLessEqual(state['clock'], 4)
                self.assertTrue(any('content-desc' in n for o in state['trace']['observations'] for n in o['nodes']))

    def test_absent_rollback_inspects_open_menu_and_closes_it(self):
        for present in (False, True):
            nodes = [ET.Element('node', text='Uninstall Fixture')]
            if present:
                nodes.append(ET.Element('node', text='Roll back Fixture'))
            with self.subTest(present=present), patch.object(lc.em, 'open_plugin_actions') as opened, \
                    patch.object(lc.em, 'wait_for'), patch.object(lc.em, 'screen', return_value=nodes), \
                    patch.object(lc.em, 'adb') as adb:
                if present:
                    with self.assertRaisesRegex(lc.em.TestFailure, 'Roll back Fixture'):
                        lc.em.assert_plugin_action_absent('Fixture', 'Roll back')
                else:
                    lc.em.assert_plugin_action_absent('Fixture', 'Roll back')
                opened.assert_called_once_with('Fixture')
                adb.assert_called_once_with('shell', 'input', 'keyevent', 'KEYCODE_BACK')

    def test_absence_cannot_pass_if_menu_disappeared(self):
        with patch.object(em, 'open_plugin_actions'), patch.object(em, 'wait_for'), \
                patch.object(em, 'screen', return_value=[]), patch.object(em, 'adb'):
            with self.assertRaisesRegex(em.TestFailure, 'menu'):
                em.assert_plugin_action_absent('Fixture', 'Roll back')


class Observations(unittest.TestCase):
    def recovery_search(self, *, initial=0, target=True, absent=False):
        # Model disjoint endpoint views from PR187's failure. The 3x fling gain
        # is a stress control, not a measured device coefficient.
        state = {'offset': initial, 'clock': 0, 'views': [], 'swipes': []}
        top, bottom, end = 550, 2208, 6000

        def screen():
            state['clock'] += 2
            offset = state['offset']
            state['views'].append(offset)
            root = ET.Element('node', bounds='[0,0][1080,2340]')
            body = ET.SubElement(root, 'node', bounds=f'[0,{top}][1080,{bottom}]', scrollable='true')
            for y in range(600, 8200, 100):
                if top <= y - offset and y + 40 - offset <= bottom:
                    ET.SubElement(body, 'node', text=f'row {y}', bounds=f'[44,{y-offset}][1036,{y+40-offset}]')
            if target and top <= 2400 - offset and 2448 - offset <= bottom:
                ET.SubElement(body, 'node', text='Disable Probe', bounds=f'[44,{2400-offset}][600,{2448-offset}]')
            return list(root.iter('node'))

        def adb(*args, **kwargs):
            if args == ('shell', 'wm', 'size'):
                return 'Physical size: 1080x2340'
            self.assertEqual(('shell', 'input', 'swipe'), args[:3])
            x1, y1, x2, y2, duration = map(int, args[3:])
            state['swipes'].append((x1, y1, x2, y2, duration))
            gain = 1 if duration >= 800 else 3
            state['offset'] = max(0, min(end, state['offset'] + gain * (y1 - y2)))
            state['clock'] += duration / 1000
            return ''

        def sleep(seconds):
            state['clock'] += seconds

        with tempfile.TemporaryDirectory() as output, patch.object(em, 'OUTPUT', Path(output)), \
                patch.object(em, 'screen', side_effect=screen), patch.object(em, 'adb', side_effect=adb), \
                patch.object(em, 'crashed', return_value=False), \
                patch.object(em.time, 'monotonic', side_effect=lambda: state['clock']), \
                patch.object(em.time, 'sleep', side_effect=sleep), patch.object(em, 'TIMEOUT', 180):
            try:
                if absent:
                    em.absent('recovery launched a plugin page', lambda t: t == 'Disable Probe')
                else:
                    state['found'] = em.wait_for('recovery controls', lambda t: t == 'Disable Probe', sweep=True).get('text')
            except em.TestFailure as error:
                state['error'] = str(error)
        return state

    def test_recovery_controls_between_endpoint_views_are_observed(self):
        for initial in (0, 6000):
            with self.subTest(initial=initial):
                state = self.recovery_search(initial=initial)
                self.assertEqual('Disable Probe', state.get('found'))
                self.assertLess(state['clock'], 180)
                for x1, y1, x2, y2, duration in state['swipes']:
                    self.assertTrue(0 < x1 == x2 < 1080)
                    self.assertTrue(550 < min(y1, y2) < max(y1, y2) < 2208)
                    self.assertLessEqual(abs(y1 - y2), 400)
                    self.assertEqual(800, duration)

    def test_missing_recovery_controls_still_fail_at_original_deadline(self):
        state = self.recovery_search(target=False)
        self.assertIn('timed out', state.get('error', ''))
        self.assertNotIn('found', state)
        self.assertGreaterEqual(state['clock'], 180)
        self.assertLess(state['clock'], 184)

    def test_absence_cannot_pass_over_a_page_between_endpoint_views(self):
        state = self.recovery_search(absent=True)
        self.assertIn('recovery launched a plugin page', state.get('error', ''))

    def test_absence_covers_long_list_from_bottom_back_to_bottom(self):
        state = self.recovery_search(initial=6000, target=False, absent=True)
        self.assertNotIn('error', state)
        self.assertIn(0, state['views'])
        self.assertEqual(6000, state['offset'])
        self.assertGreater(len(state['swipes']), 6)

    def test_emulator_scroll_does_not_guess_when_body_is_missing(self):
        for bounds in ('', '[0,0][0,0]', '[0,-100][1080,100]'):
            with self.subTest(bounds=bounds), patch.object(em, 'adb') as adb:
                nodes = [ET.Element('node', bounds=bounds, scrollable='true')]
                em.scroll(True, nodes)
                adb.assert_not_called()

    def host_readiness(self, *, empty_list_present):
        # The recorded R8 screen ends at the data section; the code list sits below it.
        state = {'clock': 0, 'position': 0, 'swipes': []}

        def screen():
            labels = ['Theta', 'Device runtime environment', 'No selected data packages']
            if state['position'] > 0 and empty_list_present:
                labels += ['Code packages', 'No plugins installed']
            return [ET.Element('node', scrollable='true', bounds='[0,268][1080,2208]')] + [
                ET.Element('node', text=text) for text in labels]

        def adb(*args, **kwargs):
            if args == ('shell', 'wm', 'size'):
                return 'Physical size: 1080x2340'
            if args[:3] == ('shell', 'input', 'swipe'):
                down = int(args[4]) > int(args[6])
                state['swipes'].append(down)
                state['position'] = max(0, min(1, state['position'] + (1 if down else -1)))
            return ''

        def sleep(seconds):
            state['clock'] += seconds

        class ReadyForPlugin(Exception):
            pass

        with patch.object(em, 'adb', side_effect=adb), \
                patch.object(em, 'tap_text'), patch.object(em, 'open_plugins'), patch.object(em, 'screen', side_effect=screen), \
                patch.object(em, 'crashed', return_value=False), \
                patch.object(em, 'install_plugin', side_effect=ReadyForPlugin) as install, \
                patch.object(em.time, 'monotonic', side_effect=lambda: state['clock']), \
                patch.object(em.time, 'sleep', side_effect=sleep), patch.object(em, 'TIMEOUT', 8):
            if empty_list_present:
                with self.assertRaises(ReadyForPlugin):
                    em.run('host.apk', 'probe.apk', None)
                install.assert_called_once_with('probe.apk', 'Probe')
            else:
                with self.assertRaisesRegex(em.TestFailure, 'host shows up: timed out'):
                    em.run('host.apk', 'probe.apk', None)
                install.assert_not_called()
        return state

    def test_host_readiness_finds_empty_code_list_below_environment_and_data(self):
        state = self.host_readiness(empty_list_present=True)
        self.assertEqual([True], state['swipes'])
        self.assertLess(state['clock'], 8)

    def test_host_readiness_missing_empty_code_list_keeps_deadline_and_blocks_install(self):
        state = self.host_readiness(empty_list_present=False)
        self.assertIn(True, state['swipes'])
        self.assertIn(False, state['swipes'])
        self.assertGreaterEqual(state['clock'], 8)
        self.assertLess(state['clock'], 9)

    def test_return_to_hello_sweeps_below_language_controls(self):
        class ReachedReturn(Exception):
            pass
        def waiting(description, matches, **kwargs):
            if description == 'back on the list':
                self.assertTrue(matches('Hello'))
                self.assertFalse(matches('Theta'))
                self.assertTrue(kwargs.get('sweep', False), 'Hello card is below language controls')
                raise ReachedReturn()
        with patch.object(em, 'adb'), patch.object(em, 'install_plugin'), patch.object(em, 'tap_card'), patch.object(em, 'tap_text'), patch.object(em, 'open_plugins'), patch.object(em, 'wait_for', side_effect=waiting):
            with self.assertRaises(ReachedReturn):
                em.run('host.apk', 'probe.apk', 'hello.apk')

    def test_restored_list_sweeps_below_language_controls(self):
        class ReachedRestore(Exception):
            pass
        def waiting(description, matches, **kwargs):
            if description == 'host restored after deletion':
                self.assertTrue(matches('Hello'))
                self.assertFalse(matches('Probe'))
                self.assertTrue(kwargs.get('sweep', False))
                raise ReachedRestore()
            return ET.Element('node', text='PASS 18/18')
        with patch.object(em, 'adb', return_value='onDisable\ncleanup:second\ncleanup:first'), patch.object(em, 'install_plugin'), \
                patch.object(em, 'tap_card'), patch.object(em, 'tap_text'), patch.object(em, 'open_plugins'), \
                patch.object(em, 'tap_plugin_action') as action, patch.object(em, 'tap'), \
                patch.object(em, 'absent'), patch.object(em, 'wait_for', side_effect=waiting):
            with self.assertRaises(ReachedRestore):
                em.run('host.apk', 'probe.apk', 'hello.apk')
        action.assert_called_once_with('Probe', 'Uninstall')

    def rejection(self, text):
        run = sig.Acceptance.__new__(sig.Acceptance)
        run.lc = Mock()
        run.lc.events.return_value = []
        def wait(description, predicate):
            result = predicate()
            if result is False:
                raise RuntimeError('no specific rejection observed')
            return result
        run.lc.wait.side_effect = wait
        run.report = {'verified_artifacts': {'tampered': {'manifest': {'id': 'test.fixture'}}}}
        run.artifacts = ROOT
        run.current = 'byte-tampered'
        run.observations = []
        run.screen = lambda: [ET.Element('node', text=text)]
        run.snapshot = Mock()
        run.reject('tampered')
        return run.observations[0]['rejection']

    def test_signature_entry_finds_version_between_list_ends(self):
        # Model the recorded list: a fling skips from the header to the actions.
        position = 2
        def screen():
            labels = ['Code packages', 'Fixture · 1.0', 'Disable Fixture']
            return [ET.Element('node', bounds='[0,268][1080,2208]', scrollable='true'),
                    ET.Element('node', text=labels[position], bounds='[44,500][600,580]')]

        def adb(*args, **kwargs):
            nonlocal position
            self.assertEqual(('shell', 'input', 'swipe'), args[:3])
            start, end, duration = int(args[4]), int(args[6]), int(args[7])
            step = 1 if abs(start - end) <= 400 and duration >= 800 else 2
            position = max(0, min(2, position + (step if start > end else -step)))

        # Load isolated helpers since the signature entry binds its own transport.
        lifecycle = load('signature_version_search', 'lifecycle-acceptance.py')
        with tempfile.TemporaryDirectory() as output, patch.object(sig.Acceptance, 'adb', side_effect=adb), \
                patch.object(sig.Acceptance, 'screen', side_effect=screen), \
                patch.object(lifecycle.em, 'crashed', return_value=False), \
                patch.object(lifecycle, 'TIMEOUT', 2):
            sig.Acceptance(lifecycle, Path(output), None, None, {})
            node = lifecycle.text('Fixture · 1.0')
            self.assertEqual('Fixture · 1.0', node.get('text'))

    def test_localized_signature_invalid_is_specific(self):
        for locale in ('values', 'values-zh'):
            text = resource(locale, 'failure_signature_invalid')
            with self.subTest(locale=locale):
                self.assertEqual(text, self.rejection(text))

    def test_unrelated_errors_and_wrong_reason_do_not_pass(self):
        for locale in ('values', 'values-zh'):
            for key in ('operation_failed', 'failure_signer_mismatch', 'failure_digest_mismatch'):
                with self.subTest(locale=locale, key=key):
                    with self.assertRaisesRegex(RuntimeError, 'no specific rejection'):
                        self.rejection(resource(locale, key))

    def test_signed_and_unsigned_dialogs_match_open_plugin_resources(self):
        open_tree = ET.parse(ROOT / 'app/src/main/res/values/open_plugin_strings.xml').getroot()
        open_res = {n.get('name'): n.text.replace("\\'", "'") for n in open_tree}
        digest = 'a' * 64
        for name, signer, expected_texts in (
            ('baseline-v1', digest, [
                'test.fixture',
                resource('values', 'integrity_notice'),
                resource('values', 'signer_digest_title'),
                digest,
                open_res['open_signer_update_notice'],
            ]),
            ('unsigned', None, [
                'test.fixture',
                open_res['open_signer_status_unsigned_title'],
                open_res['open_signer_unsigned_notice'],
            ]),
        ):
            with self.subTest(name=name):
                run = sig.Acceptance.__new__(sig.Acceptance)
                run.lc = Mock()
                run.lc.matching.side_effect = lambda label, pred, texts=expected_texts: next(
                    ET.Element('node', text=t) for t in texts if pred(t)
                )
                run.report = {'verified_artifacts': {
                    name: {'manifest': {'id': 'test.fixture', 'version': '2.0'}, 'signer_sha256': signer}
                }}
                run.current = name
                run.observations = []
                run.snapshot = Mock()
                run.fingerprint_dialog(name)
                self.assertEqual(1, len(run.observations))
                self.assertEqual(signer, run.observations[0]['expected_fingerprint'])

    def test_open_acceptance_cases_allow_unsigned_and_cross_signer_while_rejecting_tampered(self):
        run = sig.Acceptance.__new__(sig.Acceptance)
        run.lc = Mock()
        run.em = Mock()
        run.em.crashed.return_value = False
        run.report = {'cases': []}
        run.snapshot = Mock()
        run.unsigned_install = Mock()
        run.different_signer_upgrade = Mock()
        run.invalid = Mock()
        run.case('unsigned')
        run.unsigned_install.assert_called_once_with()
        run.case('different-signer-update')
        run.different_signer_upgrade.assert_called_once_with()
        run.case('byte-tampered')
        run.invalid.assert_called_once_with('tampered')

    def test_version_and_restart_resources_are_specific(self):
        for key in ('failure_higher_version', 'failure_restart_pending'):
            def matching(description, predicate):
                self.assertEqual(key, description)
                for locale in ('values', 'values-zh'):
                    self.assertTrue(predicate(resource(locale, key)))
                    self.assertFalse(predicate(resource(locale, 'operation_failed')))
                    self.assertFalse(predicate(resource(locale, 'failure_signer_mismatch')))
                    other = 'failure_restart_pending' if key == 'failure_higher_version' else 'failure_higher_version'
                    self.assertFalse(predicate(resource(locale, other)))
            with self.subTest(key=key), patch.object(lc, 'matching', side_effect=matching):
                lc.resource_text(key)

    def test_diagnostic_requires_specific_host_reason(self):
        def waiting(description, predicate):
            return predicate()
        reason = 'Initialization timed out; restart required'
        with patch.object(lc, 'wait', side_effect=waiting), patch.object(lc, 'adb') as adb:
            for message, expected in ((reason, True), ('Operation failed', False),
                                      ('APK signature verification failed', False), ('', False)):
                adb.return_value = message
                self.assertEqual(expected, lc.diagnostic('init timeout', lambda line: reason in line))
                adb.assert_called_with('logcat', '-d', '-v', 'raw', 'ThetaUi:W', '*:S')

    def test_confirmation_is_never_rejection(self):
        with self.assertRaisesRegex(RuntimeError, 'gate bypass'):
            self.rejection('Install Fixture 2.0?')

class ChatNavigation(unittest.TestCase):
    def plugin_header(self):
        return [ET.Element('node', text=label) for label in ('Extensions and plugins', 'Manage')]

    def test_partial_plugin_header_and_import_action_do_not_signal_arrival(self):
        for label in ('Extensions and plugins', 'Manage', 'Import code APK'):
            with self.subTest(label=label), patch.object(em, 'screen', return_value=[ET.Element('node', text=label)]):
                self.assertFalse(em.plugin_entry_ready())

    def test_start_opens_plugins_from_observed_chat_entry(self):
        entry = ET.Element('node', text='Plugins and diagnostics', clickable='true', bounds='[0,0][200,60]')
        def immediate_wait(label, predicate, **kwargs):
            self.assertFalse(predicate())
            self.assertTrue(predicate())
        with patch.object(lc, 'adb'), patch.object(lc, 'wait', side_effect=immediate_wait), \
                patch.object(lc.em, 'screen', side_effect=[[entry], self.plugin_header()]), patch.object(lc.em, 'tap') as tap:
            lc.start()
        self.assertEqual([entry.get('bounds')], [c.args[0].get('bounds') for c in tap.call_args_list])

    def test_start_opens_drawer_then_plugins_from_observed_nodes(self):
        menu = ET.Element('node', {'content-desc': 'Open navigation menu', 'bounds': '[0,0][48,48]'})
        entry = ET.Element('node', text='Plugins and diagnostics', clickable='true', bounds='[0,80][240,128]')
        def immediate_wait(label, predicate, **kwargs):
            self.assertFalse(predicate())
            self.assertFalse(predicate())
            self.assertTrue(predicate())
        with patch.object(lc, 'adb'), patch.object(lc, 'wait', side_effect=immediate_wait), \
                patch.object(lc.em, 'screen', side_effect=[[menu], [entry], self.plugin_header()]), patch.object(lc.em, 'tap') as tap:
            lc.start()
        self.assertEqual([n.get('bounds') for n in (menu, entry)],
                         [c.args[0].get('bounds') for c in tap.call_args_list])

    def test_current_drawer_label_navigates_before_confirming_plugin_header(self):
        # PR295's failed device screenshot is stuck on this current drawer label.
        menu = ET.Element('node', {'content-desc': 'Open navigation menu', 'bounds': '[0,0][48,48]'})
        entry = ET.Element('node', text=resource('values', 'chat_plugins'), clickable='true', bounds='[0,80][240,128]')
        for runner in (em, lc.em):
            with self.subTest(runner=runner.__name__), \
                    patch.object(runner, 'screen', side_effect=[[menu], [entry], self.plugin_header()]), \
                    patch.object(runner, 'tap') as tap:
                self.assertFalse(runner.plugin_entry_ready())
                self.assertFalse(runner.plugin_entry_ready())
                self.assertTrue(runner.plugin_entry_ready())
                self.assertEqual([n.get('bounds') for n in (menu, entry)],
                                 [c.args[0].get('bounds') for c in tap.call_args_list])

    def test_current_drawer_entry_alone_is_not_plugin_management(self):
        entry = ET.Element('node', text=resource('values', 'chat_plugins'), clickable='true', bounds='[0,80][240,128]')
        with patch.object(em, 'screen', return_value=[entry]), patch.object(em, 'tap') as tap:
            self.assertFalse(em.plugin_entry_ready())
        self.assertEqual([entry.get('bounds')], [c.args[0].get('bounds') for c in tap.call_args_list])

    def test_current_label_in_clickable_row_uses_visible_text_bounds(self):
        row = ET.Element('node', clickable='true', enabled='true', bounds='[0,80][240,128]')
        label = ET.SubElement(row, 'node', text=resource('values', 'chat_plugins'),
                              clickable='false', bounds='[20,90][260,120]')
        with patch.object(em, 'screen', return_value=[row, label]), patch.object(em, 'tap') as tap:
            self.assertFalse(em.plugin_entry_ready())
        self.assertEqual(['[20,90][240,120]'], [c.args[0].get('bounds') for c in tap.call_args_list])

    def test_visible_title_and_disabled_or_clipped_entry_do_not_get_tapped(self):
        for attributes in (
            dict(clickable='false', bounds='[20,90][240,120]'),
            dict(clickable='true', enabled='false', bounds='[20,90][240,120]'),
            dict(clickable='true', bounds='[0,0][0,0]'),
        ):
            node = ET.Element('node', text=resource('values', 'chat_plugins'), **attributes)
            with self.subTest(attributes=attributes), patch.object(em, 'screen', return_value=[node]), \
                    patch.object(em, 'tap') as tap:
                self.assertFalse(em.plugin_entry_ready())
                tap.assert_not_called()

    def test_all_supported_drawer_labels_still_require_destination_header(self):
        for label in (resource('values', 'chat_plugins'), 'Plugins', 'Plugins and diagnostics'):
            entry = ET.Element('node', text=label, clickable='true', bounds='[0,80][240,128]')
            with self.subTest(label=label), \
                    patch.object(em, 'screen', side_effect=[[entry], self.plugin_header()]), \
                    patch.object(em, 'tap') as tap:
                self.assertFalse(em.plugin_entry_ready())
                self.assertTrue(em.plugin_entry_ready())
                self.assertEqual([entry.get('bounds')], [c.args[0].get('bounds') for c in tap.call_args_list])

    def test_duplicate_current_or_mixed_plugin_entries_fail_without_tapping(self):
        current = resource('values', 'chat_plugins')
        for labels in ((current, current), (current, 'Plugins and diagnostics')):
            with self.subTest(labels=labels), \
                    patch.object(em, 'screen', return_value=[ET.Element('node', text=t) for t in labels]), \
                    patch.object(em, 'tap') as tap:
                with self.assertRaisesRegex(em.TestFailure, 'Ambiguous plugin navigation'):
                    em.plugin_entry_ready()
                tap.assert_not_called()

    def test_similar_plugin_text_does_not_navigate_or_signal_arrival(self):
        for label in ('Installed plugins', 'Plugins unavailable', 'Manage', 'Extensions and plugins'):
            with self.subTest(label=label), \
                    patch.object(em, 'screen', return_value=[ET.Element('node', text=label)]), \
                    patch.object(em, 'tap') as tap:
                self.assertFalse(em.plugin_entry_ready())
                tap.assert_not_called()

    def test_emulator_navigation_uses_same_drawer_path(self):
        with patch.object(em, 'plugin_entry_ready', side_effect=[False, True]), \
                patch.object(em, 'crashed', return_value=False), patch.object(em.time, 'sleep'):
            em.open_plugins()

    def test_start_keeps_existing_plugins_and_recovery_navigation(self):
        with patch.object(lc, 'adb'), patch.object(lc, 'wait', side_effect=lambda label, predicate: self.assertTrue(predicate())), \
                patch.object(lc.em, 'screen', return_value=self.plugin_header()), patch.object(lc.em, 'tap') as tap:
            lc.start()
            lc.start(recovery=True)
        tap.assert_not_called()

    def test_duplicate_chat_entry_remains_a_failure(self):
        nodes = [ET.Element('node', text='Plugins and diagnostics') for _ in range(2)]
        with patch.object(lc, 'adb'), patch.object(lc, 'wait', side_effect=lambda label, predicate: predicate()), \
                patch.object(lc.em, 'screen', return_value=nodes), patch.object(lc.em, 'tap') as tap:
            with self.assertRaises(Exception): lc.start()
        tap.assert_not_called()

    def test_fresh_resizes_logcat_buffer_after_clearing_previous_checkpoint(self):
        calls = []
        def adb(*args, **kwargs):
            calls.append(args)
            if args == ('shell', 'pm', 'path', lc.PACKAGE):
                return ''
            if args[:1] == ('install',):
                return 'Success'
            return ''
        with patch.object(lc, 'adb', side_effect=adb), \
                patch.object(lc, 'clear_logs', side_effect=lambda: calls.append(('clear_logs',))), \
                patch.object(lc, 'start'), patch.object(lc, 'text'):
            lc.fresh('host.apk')
        clear_idx = calls.index(('clear_logs',))
        resize_idx = calls.index(('logcat', '-G', '4M'))
        self.assertGreater(resize_idx, clear_idx)

    def test_main_runs_without_sigalrm(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            host = root / 'host.apk'
            hello = root / 'hello.apk'
            host.write_bytes(b'host')
            hello.write_bytes(b'hello')
            fixtures = root / 'fixtures'
            for flavor in lc.FLAVORS:
                apk = fixtures / flavor / 'release' / f'fixtures-{flavor}-release.apk'
                apk.parent.mkdir(parents=True, exist_ok=True)
                apk.write_bytes(flavor.encode())
            no_alarm = type('NoSigAlrm', (), {})()
            with patch.object(lc, 'OUTPUT', root / 'out'), \
                    patch.object(lc, 'RESULTS', []), \
                    patch.object(lc, 'EVIDENCE_ERRORS', []), \
                    patch.object(lc, 'check_device', return_value='emulator-5588'), \
                    patch.object(lc, 'case') as run_case, \
                    patch.object(lc, 'signal', no_alarm), \
                    patch.object(sys, 'argv', ['lifecycle-acceptance.py', str(host), str(fixtures), '--hello', str(hello), '--case', 'cleanupBlock']):
                self.assertEqual(0, lc.main())
            run_case.assert_called_once()

if __name__ == '__main__':
    unittest.main(verbosity=2)
