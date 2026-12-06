"""Synthetic files test gate logic only; they are never performance evidence."""
import argparse,contextlib,csv,io,json,tempfile,unittest
import shutil
from pathlib import Path
from compare_client_frames import compare
from particle_tool import frames
class ClientGateTests(unittest.TestCase):
    def fixture(self,root):
        rounds=[]
        for r in range(3):
            paths=[]
            for side,(backend,ms) in enumerate((('production-opengl',32),('production-opengl',32.01),('rt-aabb',31),('rt-aabb',31.01))):
                p=root/f'r{r}-s{side}.json';meta=dict(dimension='overworld',size=[1920,1080],fps_limit=0,vsync=False,gpu='fixture',driver='fixture',context=f'pack=fixture; source=123; options=abc; session={r}; backend={backend}; engine=abc',engine_source_sha256='abc',diagnostic_receipt_sha256='fixture-receipt',auto_throttle=False,invalid_reason='',measured_seconds=ms,process_id=r+1,process_started=f'fixture-process-{r}',backend=backend)
                p.write_text(json.dumps(meta))
                with p.with_suffix('.csv').open('w',newline='') as f:
                    w=csv.writer(f);w.writerow(('scene_frame','interval_ms','live','model_input','attack_contract_stage'));w.writerows((i,ms,65536,65536,'') for i in range(1000))
                with p.with_name(p.stem+'-camera.csv').open('w',newline='') as f:
                    w=csv.writer(f);w.writerow(('scene_frame','x','y','z','yaw_degrees','pitch_degrees','vertical_fov_degrees'));w.writerows((i,1,2,3,0,0,70) for i in range(1000))
                paths.append(str(p))
            rounds.append(dict(aa=paths[:2],candidate_aa=paths[2:],ab=[paths[0],paths[2]]))
        return dict(rounds=rounds)
    def test_backend_is_allowed_to_differ_but_camera_options_process_counts_are_not(self):
        for mutation in ('valid','options','process','counts','throttle','missing_candidate_aa','camera'):
            with self.subTest(mutation=mutation),tempfile.TemporaryDirectory() as directory:
                root=Path(directory);manifest=self.fixture(root);p=Path(manifest['rounds'][1]['ab'][1]);d=json.loads(p.read_text())
                if mutation=='options':d['context']=d['context'].replace('options=abc','options=other')
                if mutation=='process':d['process_id']=1;d['process_started']='fixture-process-0'
                if mutation=='throttle':d['auto_throttle']=True
                if mutation=='missing_candidate_aa':del manifest['rounds'][1]['candidate_aa']
                if mutation=='camera':
                    camera=p.with_name(p.stem+'-camera.csv');camera.write_text(camera.read_text().replace(',0,0,70',',0,-90,70'))
                if mutation=='counts':p.with_suffix('.csv').write_text(p.with_suffix('.csv').read_text().replace('65536','32000'))
                p.write_text(json.dumps(d))
                if mutation=='valid':self.assertTrue(compare(manifest)['frame_gate_pass'])
                else:
                    with self.assertRaises(ValueError):compare(manifest)
    def current_fixture(self, root, factor):
        manifest=self.fixture(root)
        manifest.update(comparison='particle-engine',factor=factor)
        for number,group in enumerate(manifest['rounds']):
            for index,source in enumerate(group['aa']+group['candidate_aa']):
                p=Path(source)
                data=json.loads(p.read_text())
                candidate=index>=2
                native=factor=='simulation' and candidate
                casting='OFF' if factor=='casting' and candidate else 'FULL'
                backend='requested=dxr active=running abi=13 simulation_api=dxr' if native else 'requested=gl active=running abi=13 simulation_api=opengl'
                active='casting=active (current frame, age=0)' if casting=='FULL' else 'casting=off (disabled)'
                data.update(schema=7,backend=backend,
                            build_sha256=('b' if factor=='common' and candidate else 'a')*64,
                            receiving_requested=True,shadow_quality=casting,
                            shadow_path_at_end=active+'; receiving=native',
                            process_id=number*6+index)
                data.pop('diagnostic_receipt_sha256')
                p.write_text(json.dumps(data))
                if native:
                    p.with_name(p.stem+'-spatial.csv').write_text(
                        'scene_epoch,nonce,slot,event,native_abi\n'
                        '1,1,0,submitted,13\n1,1,0,consumed,13\n1,1,0,retired,13\n')
                    p.with_name(p.stem+'-storm.csv').write_text(
                        'worker,sequence,applied\n1,1,true\n')
            for index,source in enumerate(group['ab']):
                p=Path(source)
                dest=p.with_name(p.stem+'-ab.json')
                data=json.loads(p.read_text())
                data['process_id']=number*6+4+index
                dest.write_text(json.dumps(data))
                shutil.copyfile(p.with_suffix('.csv'),dest.with_suffix('.csv'))
                for suffix in ('-camera.csv','-spatial.csv','-storm.csv'):
                    src=p.with_name(p.stem+suffix)
                    if src.exists():
                        shutil.copyfile(src, dest.with_name(dest.stem+suffix))
                group['ab'][index]=str(dest)
        return manifest

    def test_current_capture_factors_work_through_particle_tool(self):
        for factor in ('common','simulation','casting'):
            with self.subTest(factor=factor),tempfile.TemporaryDirectory() as directory:
                root=Path(directory)
                path=root/'manifest.json'
                path.write_text(json.dumps(self.current_fixture(root,factor)))
                with contextlib.redirect_stdout(io.StringIO()):
                    frames(argparse.Namespace(manifest=path,output=root/'output'))
                report=json.loads((root/'output/frames.json').read_text())
                self.assertEqual(report['factor'],factor)
                self.assertTrue(report['frame_gate_pass'])

    def test_particle_engine_requires_independent_windows(self):
        with tempfile.TemporaryDirectory() as directory:
            manifest=self.current_fixture(Path(directory),'simulation')
            manifest['rounds'][0]['ab'][0]=manifest['rounds'][0]['aa'][0]
            with self.assertRaisesRegex(ValueError,'independent'):
                compare(manifest)

    def test_casting_requires_actual_iris_pass(self):
        with tempfile.TemporaryDirectory() as directory:
            manifest=self.current_fixture(Path(directory),'casting')
            p=Path(manifest['rounds'][0]['ab'][0])
            data=json.loads(p.read_text())
            data['shadow_path_at_end']='Iris unavailable'
            p.write_text(json.dumps(data))
            with self.assertRaisesRegex(ValueError,'active Iris MODEL pass'):
                compare(manifest)

    def test_removed_rt_camera_and_light_factors_fail_clearly(self):
        for factor in ('camera','light'):
            with self.assertRaisesRegex(ValueError,'historical'):
                compare(dict(comparison='particle-engine',factor=factor,rounds=[]))

if __name__=='__main__':unittest.main()
